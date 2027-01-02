// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.Script;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.drain;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.initial;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.join;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.messageField;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.numericField;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.segment;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.source;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.spec;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.AUDIO;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import com.google.protobuf.CodedInputStream;

import org.junit.Test;

import java.io.IOException;

// Synthetic proto2 fixtures for the pinned schema in sabr-integration/SABR_FIELDS.md.
public final class SabrFieldContractTest {
    private static void tags(final byte[] message, final int... expected) throws IOException {
        final var input = CodedInputStream.newInstance(message);
        for (final int tag : expected) {
            assertEquals(tag, input.readTag());
            assertTrue(input.skipField(tag));
        }
        assertTrue(input.isAtEnd());
    }

    private static SabrSession buffered(final SabrTrack track, final byte[] format,
                                        final int start, final int number) throws IOException {
        final var session = new SabrSession(track, 30);
        session.metadata(join(bytes(10, 1, 'v', 18, format.length), format, bytes(32, 12)));
        final byte[] header = join(bytes(18, 1, 'v', 106, format.length), format, bytes(112, 1));
        session.start(SabrWire.header(join(header, bytes(64, 1))));
        session.finish();
        session.start(SabrWire.header(join(header, bytes(72, number, 88, start, 96, 15))));
        session.finish();
        return session;
    }

    @Test
    public void verifiesWireTypesMultiplicityAndValuesAcrossBothTracks() throws IOException {
        final var video = new SabrTrack("v", 136, 1L << 33, "x", false, 1, "v2");
        final byte[] picture = bytes(8, 136, 1, 16, 128, 128, 128, 128, 32, 26, 1, 'x');
        final byte[] sound = bytes(8, 42);
        final var own = buffered(video, picture, 20, 3);
        final var peer = new SabrTrackBuffers.Snapshot(AUDIO, buffered(AUDIO, sound, 25, 4));
        own.policy(bytes(58, 2, 55, 56));
        own.contextUpdate(bytes(8, 5, 16, 4, 26, 1, 77, 32, 1, 40, 2));
        own.contextUpdate(bytes(8, 13, 16, 1, 26, 1, 78, 40, 1));
        final byte[] request = SabrWire.request(video, bytes(5), bytes(6), own, 31, peer);
        assertEquals(SabrFieldAudit.MATCH,
                SabrFieldAudit.inspect(request, video, bytes(5), own, 31, peer));
        // Tags include the low three wire-type bits. No extra scalar or repeated field.
        tags(request, 10, 18, 18, 26, 26, 42, 130, 138, 154);
        final var input = CodedInputStream.newInstance(request);
        assertEquals(10, input.readTag());
        final byte[] state = input.readByteArray();
        tags(state, 224, 320);
        assertEquals(31, numericField(state, 28));
        assertEquals(2, numericField(state, 40));
        for (final byte[] format : new byte[][]{picture, sound}) {
            assertEquals(18, input.readTag());
            assertArrayEquals(format, input.readByteArray());
        }
        assertRange(input, picture, 20, 3);
        assertRange(input, sound, 25, 4);
        assertArrayEquals(bytes(5), messageField(request, 5));
        assertArrayEquals(sound, messageField(request, 16));
        assertArrayEquals(picture, messageField(request, 17));
        final byte[] context = messageField(request, 19);
        tags(context, 10, 18, 26, 42, 48);
        assertArrayEquals(bytes(128, 1, 1, 138, 1, 2, 'v', '2'), messageField(context, 1));
        assertArrayEquals(bytes(6), messageField(context, 2));
        assertArrayEquals(bytes(55, 56), messageField(context, 3));
        assertArrayEquals(bytes(8, 5, 18, 1, 77), messageField(context, 5));
        assertEquals(13, numericField(context, 6));
    }

    private static void assertRange(final CodedInputStream input, final byte[] format,
                                    final int start, final int number) throws IOException {
        assertEquals(26, input.readTag());
        final byte[] range = input.readByteArray();
        tags(range, 10, 16, 24, 32, 40, 50);
        assertArrayEquals(format, messageField(range, 1));
        assertEquals(start, numericField(range, 2));
        assertEquals(15, numericField(range, 3));
        assertEquals(number, numericField(range, 4));
        assertEquals(number, numericField(range, 5));
        assertArrayEquals(bytes(8, start, 16, 15, 24, 232, 7), messageField(range, 6));
    }

    @Test
    public void checksOptionalAudioClockInIsolationWithWideValues() throws IOException {
        final long elapsed = (1L << 33) + 32;
        final var session = buffered(AUDIO, bytes(8, 42), 25, 4);
        final byte[] request = SabrWire.request(AUDIO, bytes(5), bytes(6), session, 34,
                null, elapsed);
        tags(request, 10, 18, 26, 42, 130, 154);
        final byte[] state = messageField(request, 1);
        tags(state, 224, 288, 320);
        assertEquals(34, numericField(state, 28));
        assertEquals(elapsed, numericField(state, 36));
        assertEquals(1, numericField(state, 40));
        tags(messageField(request, 19), 10, 18);
    }

    @Test
    public void separatesEmitterMismatchesWithoutChangingOrRetainingTheRequest()
            throws IOException {
        final var own = buffered(AUDIO, bytes(8, 42), 25, 4);
        final var other = buffered(AUDIO, bytes(8, 42), 20, 3);
        final var empty = new SabrSession(AUDIO);
        final byte[] config = bytes(5);
        final byte[] body = SabrWire.request(AUDIO, config, bytes(6), own, 31);
        final byte[] original = body.clone();
        assertEquals(SabrFieldAudit.MATCH, SabrFieldAudit.inspect(body, AUDIO, config,
                own, 31, null));
        assertEquals(SabrFieldAudit.STATE, SabrFieldAudit.inspect(body, AUDIO, config,
                own, 32, null));
        assertEquals(SabrFieldAudit.CONFIG, SabrFieldAudit.inspect(body, AUDIO, bytes(9),
                own, 31, null));
        assertEquals(SabrFieldAudit.CLIENT, SabrFieldAudit.inspect(body,
                new SabrTrack("v", 42, 0, "", true, 1, "other"), config, own, 31, null));
        assertEquals(SabrFieldAudit.SELECTION, SabrFieldAudit.inspect(body,
                new SabrTrack("v", 42, 1, "", true, 1, "x"), config, own, 31, null));
        assertEquals(SabrFieldAudit.INITIALIZATION, SabrFieldAudit.inspect(body, AUDIO,
                config, empty, 31, null));
        assertEquals(SabrFieldAudit.RANGE, SabrFieldAudit.inspect(body, AUDIO, config,
                other, 31, null));
        assertEquals(SabrFieldAudit.INVALID, SabrFieldAudit.inspect(join(body, bytes(10, 0)),
                AUDIO, config, own, 31, null));
        assertArrayEquals(original, body);
    }

    @Test
    public void zeroMillisecondsAndTickFallbackDoNotDependOnWireOrder() throws IOException {
        final byte[] ticks = bytes(122, 6, 8, 1, 16, 2, 24, 3);
        final byte[] format = bytes(24, 42);
        final var fallback = SabrWire.header(join(format, ticks));
        assertEquals(333, fallback.startMs);
        assertEquals(667, fallback.durationMs);
        for (final byte[] body : new byte[][]{join(format, bytes(88, 0), ticks),
                join(format, ticks, bytes(88, 0))}) {
            final var header = SabrWire.header(body);
            assertEquals(0, header.startMs);
            assertEquals(667, header.durationMs);
        }
        assertEquals(0, SabrWire.header(join(format, bytes(96, 0), ticks)).durationMs);
        assertThrows(IOException.class, () -> SabrWire.header(bytes(24, 42, 122, 2, 24, 0)));
        assertThrows(IOException.class, () -> SabrWire.header(bytes(24, 42, 122, 12, 8,
                255, 255, 255, 255, 255, 255, 255, 255, 127, 24, 1)));
    }

    @Test
    public void sendsWithholdsAndDiscardsOnlyIssuedContextsOnPermittedRequests()
            throws IOException {
        final byte[] wait = bytes(35, 2, 32, 1);
        final var script = new Script(
                join(bytes(57, 11, 8, 5, 16, 4, 26, 1, 77, 32, 1, 40, 2, 59, 2, 16, 5), wait),
                join(bytes(59, 3, 10, 1, 5), wait), join(bytes(59, 2, 24, 5), wait),
                join(initial(1), segment(1, 0, 12)));
        final var loader = source(script);
        loader.open(spec());
        assertArrayEquals(bytes(11, 12), drain(loader));
        assertEquals(4, script.requests.size());
        final byte[] stopped = messageField(script.body(1), 19);
        tags(stopped, 10, 18, 48);
        assertEquals(5, numericField(stopped, 6));
        final byte[] started = messageField(script.body(2), 19);
        tags(started, 10, 18, 42);
        assertArrayEquals(bytes(8, 5, 18, 1, 77), messageField(started, 5));
        tags(messageField(script.body(3), 19), 10, 18);
        loader.close();
    }

    @Test
    public void rejectsAmbiguousContextChangesAtomicallyAndResetsBetweenSessions()
            throws IOException {
        final var session = new SabrSession(AUDIO);
        session.contextUpdate(bytes(8, 5, 16, 1, 26, 1, 77, 32, 1, 40, 1));
        for (final byte[] policy : new byte[][]{bytes(), bytes(16, 5, 24, 5), bytes(16, 5, 8, 6),
                bytes(18, 2, 5), bytes(16, 5, 32, 1)}) {
            assertThrows(IOException.class, () -> session.contextSendingPolicy(policy));
            assertTrue(session.contexts().get(5).send);
        }
        session.contextUpdate(bytes(8, 5, 16, 1, 26, 1, 78, 40, 2));
        assertArrayEquals(bytes(77), session.contexts().get(5).value);
        session.contextUpdate(bytes(8, 5, 16, 1, 26, 1, 79, 40, 1));
        assertTrue(session.contexts().get(5).send);
        assertArrayEquals(bytes(79), session.contexts().get(5).value);
        session.resetPolicy();
        assertThrows(IOException.class, () -> session.contextSendingPolicy(bytes(8, 5)));
        assertTrue(session.contexts().isEmpty());
    }

    @Test
    public void reportsReceivedThresholdsAndFinalSegmentWithoutLeakingIdentifiers()
            throws IOException {
        final byte[] controls = bytes(47, 12, 10, 4, 8, 21, 16, 31, 18, 4, 16, 32, 8, 22,
                58, 2, 8, 2, 52, 8, 10, 6, 's', 'e', 'c', 'r', 'e', 't',
                53, 12, 8, 7, 18, 2, 24, 24, 18, 2, 24, 15, 24, 50);
        final byte[] metadata = bytes(42, 11, 10, 1, 'v', 18, 2, 8, 42, 24, 10, 32, 1);
        final var script = new Script(join(controls, metadata, initial(1), segment(1, 0, 12)));
        final var log = new SabrLog(null, true);
        final var loader = source(script);
        loader.attachLog(log);
        loader.open(spec());
        assertArrayEquals(bytes(11, 12), drain(loader));
        assertEquals(1, script.requests.size());
        final String report = log.summary();
        assertTrue(report.contains("fieldMatches=1 firstFieldGapCall=0 firstFieldIssue=NONE"));
        assertTrue(report.contains("declaredLastSegment=1 declaredEndMs=10"));
        assertTrue(report.contains("start=(minMs=31 minBytesPerSec=21)"));
        assertTrue(report.contains("resume=(minMs=32 minBytesPerSec=22)"));
        assertTrue(report.contains("intervalMs=7 items=2 lowestMinMs=15 noDataTimeoutMs=50"));
        assertTrue(log.snapshot().contains("REQUEST_ID(tokenPresent=true)"));
        assertFalse(log.snapshot().contains("secret"));
        assertFalse(report.contains("secret"));
        assertTrue(report.contains("deliveredBytes=2 lastMediaEndMs=10"));
        assertArrayEquals(bytes(), drain(loader));
        loader.close();
        assertTrue(log.summary().contains("deliveredBytes=2 lastMediaEndMs=10"));
        final String detail = log.snapshot();
        assertEquals(detail.indexOf("UMP_RESPONSE"), detail.lastIndexOf("UMP_RESPONSE"));
        assertEquals(detail.indexOf("RANGE call="), detail.lastIndexOf("RANGE call="));
    }

    @Test
    public void diagnosticsAreBoundedForMalformedOrTerminalControls() {
        assertEquals("47:INVALID_METADATA", UmpControlDiagnostics.describe(47, bytes(10, 1, 8)));
        assertEquals("53:INVALID_METADATA", UmpControlDiagnostics.describe(53, bytes(18, 1, 24)));
        final byte[] opaque = bytes(10, 3, 'a', 'b', 'c');
        assertEquals("SERVER_ERROR(typePresent=true code=7)",
                UmpControlDiagnostics.describe(44, join(opaque, bytes(16, 7))));
        assertEquals("SEEK(ticks=8 scale=10 source=2)",
                UmpControlDiagnostics.describe(45, bytes(8, 8, 16, 10, 24, 2)));
        assertEquals("RELOAD(paramsPresent=true)", UmpControlDiagnostics.describe(46, opaque));
    }
}

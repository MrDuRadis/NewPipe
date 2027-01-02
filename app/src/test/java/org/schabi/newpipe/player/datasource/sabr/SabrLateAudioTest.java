/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.ENDPOINT;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.Script;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.drain;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.initial;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.join;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.messageField;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.numericField;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.source;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.spec;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.timedSegment;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.AUDIO;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import com.google.protobuf.CodedInputStream;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

public final class SabrLateAudioTest {
    private static byte[] policy(final int cookie) {
        return bytes(47, 0, 58, 2, 8, 2, 52, 0, 53, 0,
                35, 13, 8, 152, 117, 16, 152, 117, 24, 224, 212, 3, 58, 1, cookie);
    }

    private static byte[] refusal() {
        return bytes(47, 0, 58, 4, 8, 3, 16, 10);
    }

    // The positions, range ends and control types match b73a1. The bytes are synthetic.
    // Replace the initial 4800 ms backoff by 1 ms. The playhead advances without sleeps.
    private static Script trace(final byte[] ninth, final byte[] tenth) throws IOException {
        return new Script(bytes(57, 11, 8, 5, 16, 4, 26, 1, 77, 32, 1, 40, 2,
                        35, 5, 32, 1, 58, 1, 55),
                join(policy(50), initial(8), timedSegment(1, 0, 9985),
                        timedSegment(2, 9985, 9984)),
                join(policy(51), timedSegment(3, 19969, 9985)),
                join(policy(52), timedSegment(4, 29954, 9984)),
                join(policy(53), timedSegment(5, 39938, 9985)),
                join(policy(54), timedSegment(6, 49923, 9984)),
                join(policy(55), timedSegment(7, 59907, 9985)),
                policy(56), ninth, tenth);
    }

    private static SabrLog playing() {
        final var log = new SabrLog(null, true);
        log.configure(SabrBatch.AUDIO_PROBE);
        log.player(SabrLog.Event.PLAYING, 0, 3);
        return log;
    }

    private static SabrDataSource open(final Script script, final SabrLog log,
                                       final long lateSample) throws IOException {
        final long[] positions = {0, 0, 4971, 14977, 24941, 34929, 44913, 54896, 64918, lateSample};
        return open(script, log, positions);
    }

    private static SabrDataSource open(final Script script, final SabrLog log,
                                       final long[] positions) throws IOException {
        final var template = source(script);
        template.attachLog(log);
        final var loader = template.forPlayback(120000, null, new SabrAttestationState(),
                () -> positions[Math.min(script.requests.size(), positions.length - 1)]);
        loader.open(spec());
        return loader;
    }

    @Test
    public void b73StopsAtNineUnlessArmedFromTheStartWithoutASeek() throws IOException {
        final var ordinary = new SabrLog(null, true);
        ordinary.player(SabrLog.Event.PLAYING, 0, 3);
        final var moved = playing();
        moved.seek(30000, 31000);
        for (final var log : new SabrLog[]{ordinary, moved}) {
            final Script script = trace(policy(57), null);
            final var loader = open(script, log, 67892);
            final var error = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> drain(loader));
            assertFalse(error.isAttestationRequired());
            assertTrue(error.isPendingWithoutMedia());
            assertEquals(9, script.requests.size());
            assertTrue(log.summary().contains("lastPolicyDecision=LIMIT"));
            assertTrue(log.summary().contains("lastMediaEndMs=69892 lastMediaCall=7"));
            assertTrue(log.summary().contains("requestMs=64918 aheadMs=4974"));
            assertTrue(log.summary().contains("lastUmp=PROTECTION_PENDING_NO_COMPLETE_MEDIA"));
        }
    }

    @Test
    public void b73CanDeliverAudioWithOrWithoutExplicitConfirmation() throws IOException {
        for (final int status : new int[]{1, 2}) {
            final Script script = trace(policy(57),
                    join(bytes(58, 2, 8, status), timedSegment(8, 69892, 30108)));
            final SabrLog log = playing();
            final var loader = open(script, log, 67892);
            try {
                assertArrayEquals(bytes(11, 1, 2, 3, 4, 5, 6, 7, 8), drain(loader));
            } finally {
                loader.close();
            }
            assertEquals(10, script.requests.size());
            assertEquals(ENDPOINT + "&rn=9", script.requests.get(9).url().toString());
            assertEquals(54896, numericField(messageField(script.body(7), 1), 28));
            assertEquals(64918, numericField(messageField(script.body(8), 1), 28));
            assertEquals(67892, numericField(messageField(script.body(9), 1), 28));
            assertArrayEquals(messageField(script.body(8), 3), messageField(script.body(9), 3));
            assertArrayEquals(bytes(57), messageField(messageField(script.body(9), 19), 3));
            log.progress(89000, 11000, true, false, 1, 200, -1);
            log.progress(90000, 10000, true, false, 1, 210, -1);
            log.configure(null);
            assertTrue(log.snapshot().contains("lateTargetMs=67892 lateCall=10"
                    + " latePositionMs=67892"));
            assertTrue(log.summary().contains("lateMediaEndMs=100000"));
            assertTrue(log.summary().contains(status == 1
                    ? "lateProtection=CONFIRMED" : "lateProtection=PENDING"));
            assertTrue(log.summary().contains(status == 1
                    ? "result=AUDIO_CONFIRMED" : "result=PROTECTION_UNCONFIRMED"));
        }
    }

    @Test
    public void b73DistinguishesAThirdGapFromARefusalAndStopsAtTen() throws IOException {
        for (final boolean required : new boolean[]{true, false}) {
            final Script script = trace(policy(57), required ? refusal() : policy(58));
            final SabrLog log = playing();
            final var loader = open(script, log, 67913);
            final var error = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> drain(loader));
            assertEquals(required, error.isAttestationRequired());
            assertEquals(10, script.requests.size());
            assertEquals(67913, numericField(messageField(script.body(9), 1), 28));
            log.player(SabrLog.Event.PLAYER_ERROR, 69845, 2000);
            log.configure(null);
            assertTrue(log.summary().contains(required
                    ? "result=ATTESTATION_REQUIRED" : "result=PENDING_NO_MEDIA"));
            assertTrue(log.summary().contains(required ? "lateUmp=ATTESTATION_REQUIRED"
                    : "lateUmp=PROTECTION_PENDING_NO_COMPLETE_MEDIA"));
            assertTrue(log.summary().contains("lateMediaEndMs=-1"));
            assertEquals(0, log.fallback());
        }
    }

    @Test
    public void noLateRequestOnRefusalMissingPolicyOrDuplicatePolicy() throws IOException {
        for (final byte[] ninth : new byte[][]{refusal(), bytes(58, 2, 8, 2),
                join(policy(57), bytes(35, 3, 58, 1, 56))}) {
            final Script script = trace(ninth, null);
            final SabrLog log = playing();
            final var loader = open(script, log, 67892);
            assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(loader));
            assertEquals(9, script.requests.size());
            assertTrue(log.summary().contains("lateTargetMs=-1 lateCall=0"));
        }
    }

    // Strip only ClientAbrState.elapsed_wall_time_ms from this small fixture. Keep
    // every other byte, including the complete stream context and selected range.
    private static byte[] withoutClock(final byte[] body) throws IOException {
        final var data = CodedInputStream.newInstance(body);
        assertEquals(10, data.readTag());
        final byte[] state = data.readByteArray();
        final var fields = CodedInputStream.newInstance(state);
        final var kept = new ByteArrayOutputStream();
        int clocks = 0;
        while (!fields.isAtEnd()) {
            final int start = fields.getTotalBytesRead();
            final int tag = fields.readTag();
            assertTrue(fields.skipField(tag));
            if (tag == (36 << 3)) {
                clocks++;
            } else {
                kept.write(state, start, fields.getTotalBytesRead() - start);
            }
        }
        assertEquals(1, clocks);
        assertTrue(kept.size() < 128);
        return join(bytes(10, kept.size()), kept.toByteArray(),
                Arrays.copyOfRange(body, data.getTotalBytesRead(), body.length));
    }

    @Test
    public void b74ClockChangesOnlyOneFieldAndLeavesTheThirdGapTerminal() throws IOException {
        final Script baseline = trace(policy(57), policy(57));
        final Script timed = trace(policy(57), policy(57));
        final SabrLog a = playing();
        final var b = new SabrLog(null, true);
        final long[] b74 = {0, 0, 4971, 14979, 24942, 34926, 44912, 54917, 64893, 67900};
        final var first = open(baseline, a, b74);
        final var second = open(timed, b, b74);
        // As on the phone, activate the trial after the loader opened.
        b.configure(SabrBatch.AUDIO_CLOCK);
        b.player(SabrLog.Event.PLAYING, 0, 3);
        assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(first));
        assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(second));
        assertEquals(10, baseline.requests.size());
        assertEquals(10, timed.requests.size());
        assertArrayEquals(baseline.body(0), timed.body(0));
        long last = 0;
        for (int i = 1; i < timed.requests.size(); i++) {
            final byte[] body = timed.body(i);
            assertArrayEquals(baseline.body(i), withoutClock(body));
            final long elapsed = numericField(messageField(body, 1), 36);
            assertTrue(elapsed >= last);
            last = elapsed;
        }
        assertTrue(last > 0);
        b.configure(null);
        assertTrue(a.summary().contains("trial=A_BASELINE"));
        assertTrue(a.summary().contains("timedCalls=0 firstTimedCall=0 lastAbrElapsedMs=-1"));
        assertTrue(b.summary().contains("trial=B_ELAPSED"));
        assertTrue(b.summary().contains("timedCalls=9 firstTimedCall=2 lastAbrElapsedMs=" + last));
        for (final var log : new SabrLog[]{a, b}) {
            final String result = log.summary();
            assertTrue(result.contains("result=PENDING_NO_MEDIA"));
            assertTrue(result.contains("cookieMatches=9 contextMatches=9 firstStateGapCall=0"));
            assertTrue(result.contains("fieldMatches=10 firstFieldGapCall=0"));
            assertTrue(result.contains("firstTargetMs=15000 lastTargetMs=15000"));
            assertTrue(result.contains("pendingGaps=3 sameCookieAtGap=1 changedCookieAtGap=2"));
            assertTrue(result.contains("latePositionMs=67900"));
            assertTrue(result.contains("policyAtMs=54917 requestMs=67900 aheadMs=1992"));
            assertTrue(result.contains("lastMediaEndMs=69892 lastMediaCall=7"));
        }
    }

    // Match b78 positions, declared duration and cookie transitions. All payloads are synthetic.
    private static Script b78Trace() throws IOException {
        return new Script(emptyCookieTrace(bytes(42, 15, 10, 1, 'v', 18, 2, 8, 42,
                24, 196, 150, 133, 21, 32, 196, 34)));
    }

    private static byte[][] emptyCookieTrace(final byte[] metadata) throws IOException {
        final byte[] init = initial(8);
        return new byte[][]{bytes(57, 11, 8, 5, 16, 4, 26, 1, 77, 32, 1, 40, 2,
                        35, 4, 32, 1, 58, 0),
                join(policy(50), metadata, Arrays.copyOfRange(init, 11, init.length),
                        timedSegment(1, 0, 9985), timedSegment(2, 9985, 9984)),
                join(policy(50), timedSegment(3, 19969, 9985)),
                join(policy(50), timedSegment(4, 29954, 9984)),
                join(policy(50), timedSegment(5, 39938, 9985)),
                join(policy(50), timedSegment(6, 49923, 9984)),
                join(policy(50), timedSegment(7, 59907, 9985)),
                policy(51), policy(52), policy(53)};
    }

    private static void verifyState(final Script script, final long[] positions,
                                    final boolean withRate) throws IOException {
        assertEquals(positions.length, script.requests.size());
        assertArrayEquals(SabrWire.initialRequest(AUDIO, bytes(5), bytes(6)), script.body(0));
        for (int i = 1; i < positions.length; i++) {
            final var state = CodedInputStream.newInstance(messageField(script.body(i), 1));
            assertEquals(224, state.readTag());
            assertEquals(positions[i], state.readInt64());
            if (withRate) {
                assertEquals(285, state.readTag());
                assertEquals(0.5f, state.readFloat(), 0f);
            }
            assertEquals(288, state.readTag());
            assertTrue(state.readInt64() >= 0);
            assertEquals(320, state.readTag());
            assertEquals(1, state.readInt32());
            assertTrue(state.isAtEnd());
        }
    }

    @Test
    public void b78EmptyCookieAndThreeChangesRemainVisibleInBothTimingTrials() throws IOException {
        final long[] positions = {0, 0, 4999, 14954, 24938, 34923, 44935, 54894, 64892, 67918};
        for (final var mode : new SabrBatch.AudioMode[]{
                SabrBatch.AudioMode.B_ELAPSED, SabrBatch.AudioMode.C_RATE}) {
            final Script script = b78Trace();
            final var log = new SabrLog(null, true);
            final var loader = open(script, log, positions);
            try {
                SabrBatch.armAudio(mode, true);
                SabrBatch.selectAudio().bind(log);
                SabrLog.activate(log);
                log.progress(0, 0, false, true, 0.5f, -1, -1);
                log.player(SabrLog.Event.PLAYING, 0, 3);
                assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(loader));
                final boolean withRate = mode == SabrBatch.AudioMode.C_RATE;
                verifyState(script, positions, withRate);
                final String result = log.summary();
                assertTrue(result.contains("result=PENDING_NO_MEDIA"));
                assertTrue(result.contains("cookieMatches=8 contextMatches=9 firstStateGapCall=0"));
                assertTrue(result.contains("emptyCookieMatches=1"));
                assertTrue(result.contains(withRate
                        ? "rateMatches=9 firstRateCall=2 lastAbrRate=0.5"
                        : "rateMatches=0 firstRateCall=0 lastAbrRate=-1.0"));
                assertTrue(result.contains("declaredLastSegment=4420 declaredEndMs=44124996"));
                assertTrue(result.contains("firstPendingGap=(call=8 elapsedMs="));
                assertTrue(result.contains("posMs=54894 fromSegment=7 advanced=false endMs=69892"
                        + " ump=POLICY_WAIT protection=PENDING cookie=CHANGED"));
                assertTrue(result.contains("pendingGaps=3 sameCookieAtGap=0 changedCookieAtGap=3"));
                assertTrue(result.contains("latePositionMs=67918"));
                assertTrue(result.contains("lastPolicyDecision=LIMIT"));
            } finally {
                loader.close();
                SabrLog.reset();
            }
        }
    }

    // Replay observed checkpoints with synthetic data and approximate intermediate B times.
    @Test
    public void b83TimingAndRateTrialsReachTheSamePendingBoundary() throws IOException {
        final byte[][] replies = emptyCookieTrace(bytes(42, 15, 10, 1, 'v', 18, 2, 8, 42,
                24, 167, 243, 249, 11, 32, 207, 19));
        final long[][] clocks = {
            {-1, 5000, 10000, 20000, 30000, 40000, 50000, 60261},
            {-1, 5000, 15146, 35077, 55062, 75115, 94974, 115061},
            {-1, 4886, 15146, 35077, 55062, 75009, 94974, 114949}
        };
        for (int trial = 0; trial < clocks.length; trial++) {
            final var log = new SabrLog(null, true);
            final var session = new SabrSession(AUDIO);
            final boolean withRate = trial == 2;
            final long[] positions = {0, 0, 4974, 14961, 24952, 34924, 44909,
                trial == 1 ? 54896 : 54894};
            for (int i = 0; i < positions.length; i++) {
                final int call = log.request(true, i, 42, session.endMs(), session.lastSegment(),
                        positions[i], i == 0 ? 0 : 15000, null, null);
                final var timing = new SabrWire.Timing(clocks[trial][i],
                        withRate && i > 0 ? 0.5f : -1f);
                final byte[] body = SabrWire.request(AUDIO, bytes(5), bytes(6), session,
                        positions[i], null, timing);
                final var trace = new SabrCallTrace();
                trace.inspectSession(SabrRequestAudit.inspect(session, body, timing),
                        SabrFieldAudit.MATCH);
                log.response(true, i, 200, 30, SabrLog.BodyType.UMP, -1, false, trace, call);
                session.beginResponse(positions[i]);
                final var reader = new UmpTrackReader(new ByteArrayInputStream(replies[i]),
                        AUDIO, session, status -> log.protection(true, call, status));
                final byte[] buffer = new byte[8];
                // The first policy-only gap can be handled by the normal bounded wait.
                // Stop this replay at that gap. Terminal behavior is covered by the loader tests.
                int count;
                int delivered = 0;
                while ((count = reader.read(buffer, 0, buffer.length)) != -1) {
                    assertTrue(count > 0);
                    delivered += count;
                }
                if (session.receivedSegment()) {
                    log.mediaEnd(true, call, session);
                }
                log.umpResponse(true, i, reader, null, call, delivered, 30);
            }
            final String result = log.summary();
            assertTrue(result.contains("lastMediaEndMs=69892 lastMediaCall=7"));
            assertTrue(result.contains("declaredLastSegment=2511 declaredEndMs=25065895"));
            assertTrue(result.contains("firstPendingGap=(call=8 elapsedMs=" + clocks[trial][7]
                    + " posMs=" + positions[7]
                    + " fromSegment=7 advanced=false endMs=69892 ump=POLICY_WAIT"));
            assertTrue(result.contains("firstAfter60=(call=" + (trial == 0 ? 8 : 6)
                    + " elapsedMs=" + clocks[trial][trial == 0 ? 7 : 5]));
            assertTrue(result.contains(withRate
                    ? "rateMatches=7 firstRateCall=2 lastAbrRate=0.5"
                    : "rateMatches=0 firstRateCall=0 lastAbrRate=-1.0"));
        }
    }

    @Test
    public void firstRequestAfterOneMinuteCanDeliverMediaBeforeThePendingGap() throws IOException {
        final var log = new SabrLog(null, true);
        final var session = new SabrSession(AUDIO);
        final long[] elapsed = {-1, 95000, 115000};
        final int[] expectedBytes = {2, 1, 0};
        final long[] positions = {0, 44935, 54894};
        final byte[][] replies = {
            join(policy(1), initial(8), timedSegment(1, 0, 59907)),
            join(policy(1), timedSegment(2, 59907, 9985)), policy(2)
        };
        for (int i = 0; i < replies.length; i++) {
            final int call = log.request(true, i, 42, session.endMs(), session.lastSegment(),
                    positions[i], 15000, null, null);
            final byte[] body = SabrWire.request(AUDIO, bytes(5), bytes(6), session,
                    positions[i], null, elapsed[i]);
            final var trace = new SabrCallTrace();
            trace.inspectSession(SabrRequestAudit.inspect(session, body, elapsed[i]),
                    SabrFieldAudit.MATCH);
            log.response(true, i, 200, 30, SabrLog.BodyType.UMP, -1, false, trace, call);
            session.beginResponse(positions[i]);
            final var reader = new UmpTrackReader(new ByteArrayInputStream(replies[i]),
                    AUDIO, session, status -> log.protection(true, call, status));
            final byte[] buffer = new byte[8];
            int delivered = 0;
            int count = reader.read(buffer, 0, buffer.length);
            while (count != -1) {
                assertTrue(count > 0);
                delivered += count;
                count = reader.read(buffer, 0, buffer.length);
            }
            assertEquals(expectedBytes[i], delivered);
            if (session.receivedSegment()) {
                log.mediaEnd(true, call, session);
            }
            log.umpResponse(true, i, reader, null, call, delivered, 30);
        }
        final String result = log.summary();
        assertTrue(result.contains("deliveredBytes=3 lastMediaEndMs=69892 lastMediaCall=2"));
        assertTrue(result.contains("firstAfter60=(call=2 elapsedMs=95000 posMs=44935"
                + " fromSegment=1 advanced=true endMs=69892 ump=COMPLETE_PENDING"));
        assertTrue(result.contains("firstPendingGap=(call=3 elapsedMs=115000 posMs=54894"
                + " fromSegment=2 advanced=false endMs=69892 ump=POLICY_WAIT"));
    }

    @Test
    public void b80ReopeningAtTheResumePointBeforePlayingIsNotATimingResult() throws IOException {
        // One possible b80 sequence. The brief report did not include OPEN events.
        final byte[] wait = bytes(57, 11, 8, 5, 16, 4, 26, 1, 77, 32, 1, 40, 2,
                35, 4, 32, 1, 58, 0);
        final var script = new Script(wait, initial(8), wait,
                join(policy(50), initial(8)), policy(51));
        final var log = new SabrLog(null, true);
        final var template = source(script);
        template.attachLog(log);
        final var loader = template.forPlayback(120000, null, new SabrAttestationState(),
                () -> 69845);
        try {
            SabrBatch.armAudio(SabrBatch.AudioMode.C_RATE, false);
            SabrBatch.selectAudio().bind(log);
            loader.open(spec());
            SabrLog.activate(log);
            log.speed(1f, 0);
            assertEquals(1, loader.read(new byte[8], 0, 8));
            loader.close();
            log.progress(69845, 0, false, true, 1, -1, -1);
            loader.open(spec().subrange(69845));
            final var error = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> drain(loader));
            assertFalse(error.isAttestationRequired());
            log.player(SabrLog.Event.PLAYER_ERROR, 69845, 2000);
            SabrLog.activate(null);
            final String result = SabrBatch.export(false);
            assertEquals(5, script.requests.size());
            assertTrue(result.contains("result=INVALID_RESUME startMs=-1 moved=false"));
            assertTrue(result.contains("opens=2 firstOpenMs=0 lastOpenMs=69845"));
            assertTrue(result.contains("initialCalls=2 continuations=3"));
            assertTrue(result.contains("lastMediaEndMs=-1 lastMediaCall=0"));
            assertTrue(result.contains("lastUmp=PROTECTION_PENDING_NO_COMPLETE_MEDIA"));
            assertTrue(result.contains("lastPolicyDecision=NO_PROGRESS"));
            assertTrue(result.contains("timedCalls=1 firstTimedCall=2"));
            assertTrue(result.contains("rateMatches=1 firstRateCall=2"));
            assertTrue(result.contains("firstPendingCall=4"));
            assertFalse(result.contains("result=PENDING_NO_MEDIA"));
        } finally {
            loader.close();
            SabrLog.reset();
        }
    }

    @Test
    public void clockCannotCauseAnotherRequestAfterRefusal() throws IOException {
        final var log = new SabrLog(null, true);
        log.configure(SabrBatch.AUDIO_CLOCK);
        log.player(SabrLog.Event.PLAYING, 0, 3);
        final Script script = trace(refusal(), policy(57));
        final var loader = open(script, log, 67900);
        assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(loader)).isAttestationRequired());
        assertEquals(9, script.requests.size());
        assertTrue(log.summary().contains("result=ATTESTATION_REQUIRED"));
        assertTrue(log.summary().contains("timedCalls=8 firstTimedCall=2"));
        assertTrue(log.summary().contains("lateTargetMs=-1 lateCall=0"));
    }

    @Test
    public void missedReserveDoesNotCreateACall() throws IOException {
        final Script script = trace(policy(57), null);
        final SabrLog log = playing();
        final var loader = open(script, log, 69100);
        assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(loader));
        assertEquals(9, script.requests.size());
        assertTrue(log.summary().contains("lateTargetMs=67892 lateCall=0"));
        assertTrue(log.snapshot().contains("POLICY_STALLED"));
    }

    @Test
    public void anEmptyLateBackoffCannotStartAnotherExchange() throws IOException {
        final Script script = trace(policy(57), bytes(58, 2, 8, 2, 35, 2, 32, 1));
        final var loader = open(script, playing(), 67892);
        assertThrows(SabrDataSource.ControlFailure.class, () -> drain(loader));
        assertEquals(10, script.requests.size());
    }
}

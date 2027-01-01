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
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import org.junit.Test;

import java.io.IOException;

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
        return new Script(bytes(35, 5, 32, 1, 58, 1, 55),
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

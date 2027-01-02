/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import org.junit.Test;

import java.io.IOException;

public final class SabrReadaheadTest {
    private static void bufferFirstSegment(final SabrSession session) throws IOException {
        session.metadata(bytes(10, 1, 'v', 18, 2, 8, 42, 32, 2));
        session.start(SabrWire.header(bytes(8, 1, 18, 1, 'v', 24, 42, 64, 1, 112, 1)));
        session.finish();
        session.start(SabrWire.header(bytes(8, 2, 18, 1, 'v', 24, 42, 72, 1,
                88, 0, 96, 160, 156, 1, 112, 1)));
        session.finish();
    }

    @Test
    public void usesTrackSpecificTargetsAndLimitsTheWaitToTheRemainingBudget()
            throws IOException {
        // Audio 15 s, video 17 s, maximum interval 8 s.
        final byte[] policy = bytes(8, 152, 117, 16, 232, 132, 1, 24, 192, 62);
        for (final boolean audio : new boolean[]{true, false}) {
            final var track = new SabrTrack("v", 42, 0, "", audio, 1, "x");
            final var session = new SabrSession(track);
            session.policy(policy);
            assertEquals(0, session.readaheadWaitMs(0, 0));
            bufferFirstSegment(session);
            assertEquals(audio ? 5000 : 3000, session.readaheadWaitMs(0, 0));
            assertEquals(300, session.readaheadWaitMs(0, 7700));
            assertEquals(0, session.readaheadWaitMs(0, 8100));
            assertEquals(0, session.readaheadWaitMs(6000, 0));
            session.beginResponse();
            assertEquals(0, session.targetMs());
            session.policy(policy);
            assertEquals(0, session.readaheadWaitMs(0, 0));
        }
    }

    @Test
    public void pauseExtendsOnlyTheLocalReadaheadBudget() throws IOException {
        final var session = new SabrSession(new SabrTrack("v", 42, 0, "", true, 1, "x"));
        bufferFirstSegment(session);
        session.policy(bytes(8, 152, 117, 24, 224, 212, 3));
        // b69 trial 6 had 18,999 ms ahead at the 30,002 ms local deadline.
        assertEquals(0, session.readaheadWaitMs(1001, 30002));
        assertEquals(3999, session.readaheadWaitMs(1001, 30002, 24033));
        assertEquals(0, session.readaheadWaitMs(5001, 34002, 24033));
        assertEquals(100, session.readaheadWaitMs(1001, 59900, 53000));
        assertEquals(0, session.readaheadWaitMs(1001, 60000, 53000));
    }

    @Test
    public void lateWaitRequiresConsecutiveCleanControlsAndEnoughHeadroom() throws IOException {
        final var track = new SabrTrack("v", 42, 0, "", true, 1, "x");
        final byte[] policy = bytes(8, 152, 117, 24, 224, 212, 3, 58, 1, 56);
        for (int i = 0; i < 6; i++) {
            final var session = new SabrSession(track, 0, position -> position == 18000);
            bufferFirstSegment(session);
            session.beginResponse(5000);
            session.policy(policy);
            assertTrue(session.planPolicyWait(i != 1));
            assertEquals(15000, session.resumeAtMs());
            session.beginResponse(i == 3 ? 14999 : 15026);
            if (i == 4) {
                // A 4 s minimum leaves less than the required 2 s of progress.
                session.policy(bytes(8, 152, 117, 24, 224, 212, 3, 40, 160, 31, 58, 1, 56));
            } else if (i == 5) {
                session.policy(bytes(8, 152, 117, 24, 224, 212, 3));
            } else {
                session.policy(policy);
            }
            assertEquals(i == 0, session.planPolicyWait(i != 2));
            if (i == 0) {
                assertEquals(2974, session.readaheadWaitMs(15026, 0));
                assertFalse(session.policyWaitReady(17999));
                assertTrue(session.policyWaitReady(18000));
                assertFalse(session.policyWaitReady(19001));
                assertEquals(0, session.readaheadWaitMs(15026, 30000));
                assertFalse(session.policyWaitReady(15026));
            } else {
                assertEquals(-1, session.resumeAtMs());
            }
        }
    }

    @Test
    public void missingMinimumDoesNotReuseThePreviousPolicy() throws IOException {
        final var session = new SabrSession(new SabrTrack("v", 42, 0, "", true, 1, "x"));
        bufferFirstSegment(session);
        session.policy(bytes(40, 160, 156, 1));
        session.beginResponse(4500);
        session.policy(bytes(8, 152, 117, 24, 224, 212, 3, 58, 1, 56));
        assertTrue(session.planPolicyWait());
        assertEquals(14500, session.resumeAtMs());
    }

    @Test
    public void respectsTrackMinimumAndResetsTheScheduledPosition() throws IOException {
        for (final boolean audio : new boolean[]{true, false}) {
            final var session = new SabrSession(new SabrTrack("v", 42, 0, "", audio, 1, "x"));
            bufferFirstSegment(session);
            // A minimum above the current buffer must never schedule a later POST.
            session.beginResponse(5000);
            session.policy(bytes(8, 152, 117, 16, 152, 117, 24, 224, 212, 3,
                    40, 160, 156, 1, 48, 160, 156, 1, 58, 1, 56));
            assertFalse(session.planPolicyWait());
            session.beginResponse(5000);
            // Audio minimum 8 s, video minimum 10 s.
            session.policy(bytes(8, 152, 117, 16, 152, 117, 24, 224, 212, 3,
                    40, 192, 62, 48, 144, 78, 58, 1, 56));
            assertTrue(session.planPolicyWait());
            final long resume = audio ? 12000 : 10000;
            assertEquals(resume, session.resumeAtMs());
            assertFalse(session.policyWaitReady(7000));
            assertTrue(session.policyWaitReady(resume));
            assertEquals(resume - 7000, session.readaheadWaitMs(7000, 1000));
            assertEquals(100, session.readaheadWaitMs(7000, 29900));
            session.beginResponse(resume);
            assertEquals(-1, session.resumeAtMs());
        }
    }
}

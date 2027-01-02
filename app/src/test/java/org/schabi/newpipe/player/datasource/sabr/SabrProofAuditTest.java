// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.AUDIO;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import org.junit.Test;
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;

import java.io.IOException;

import okhttp3.Call;

public final class SabrProofAuditTest {
    @Test
    public void b78DistinguishesTheEmptyFirstCookieFromAnAbsentCookie() throws IOException {
        final var session = new SabrSession(AUDIO);
        session.beginResponse(0);
        session.policy(bytes(32, 192, 37, 58, 0));
        assertEquals(4800, session.delayMs());
        assertEquals(SabrSession.CookieChange.EMPTY, session.cookieChange());
        final byte[] body = SabrWire.request(AUDIO, bytes(5), bytes(6), session, 0);
        assertEquals(0, SabrProofAudit.single(SabrProofAudit.single(body, 19), 3).length);
        final var audit = SabrRequestAudit.inspect(session, body, -1);
        assertTrue(audit.consistent());
        assertEquals(SabrRequestAudit.Path.EMPTY_MATCH, audit.cookie());
        final byte[] absent = SabrWire.initialRequest(AUDIO, bytes(5), bytes(6));
        assertFalse(SabrRequestAudit.inspect(session, absent, -1).consistent());
        session.beginResponse(0);
        session.policy(bytes(32, 1));
        assertEquals(SabrSession.CookieChange.ABSENT, session.cookieChange());
        assertEquals(SabrRequestAudit.Path.ABSENT,
                SabrRequestAudit.inspect(session, absent, -1).cookie());
        assertFalse(SabrRequestAudit.inspect(session, body, -1).consistent());
    }

    @Test
    public void rateNeedsASinglePositiveFiniteFloatAndAMatchingSample() {
        final var session = new SabrSession(AUDIO);
        final var expected = new SabrWire.Timing(-1, 0.5f);
        final byte[] half = bytes(10, 6, 157, 2, 0, 0, 0, 63, 154, 1, 0);
        assertTrue(SabrRequestAudit.inspect(session, half, expected).consistent());
        assertFalse(SabrRequestAudit.inspect(session, half, -1).consistent());
        assertFalse(SabrRequestAudit.inspect(session, half,
                new SabrWire.Timing(-1, 1f)).consistent());
        for (final byte[] invalid : new byte[][]{
                bytes(10, 3, 152, 2, 1, 154, 1, 0),
                bytes(10, 6, 157, 2, 0, 0, 0, 0, 154, 1, 0),
                bytes(10, 6, 157, 2, 0, 0, 128, 127, 154, 1, 0),
                bytes(10, 6, 157, 2, 0, 0, 192, 127, 154, 1, 0),
                bytes(10, 12, 157, 2, 0, 0, 0, 63, 157, 2, 0, 0, 0, 63, 154, 1, 0)}) {
            assertEquals(SabrRequestAudit.Path.INVALID,
                    SabrRequestAudit.inspect(session, invalid, expected).rate());
        }
    }

    private static PoTokenDiagnostics sample() {
        return new PoTokenDiagnostics(PoTokenDiagnostics.Origin.FRESH, 1, null);
    }

    @Test
    public void associatesOnlyTheOriginalExtractionAndNeverTrustsMissingEvidence()
            throws IOException {
        final var first = sample();
        final var second = sample();
        final byte[] selected = bytes(250);
        final byte[] body = SabrWire.initialRequest(AUDIO, bytes(5), selected);
        SabrProofAudit.issued(first, "-g==");
        SabrProofAudit.issued(second, "AQI=");
        assertEquals(SabrProofAudit.Path.MATCH, SabrProofAudit.inspect(first, selected, body));
        assertEquals(SabrProofAudit.Path.SOURCE_MISMATCH,
                SabrProofAudit.inspect(second, selected, body));
        assertEquals(SabrProofAudit.Path.BODY_MISMATCH,
                SabrProofAudit.inspect(first, bytes(251), body));
        assertEquals(SabrProofAudit.Path.UNOBSERVED, SabrProofAudit.inspect(null, selected, body));
        SabrProofAudit.reset();
        assertEquals(SabrProofAudit.Path.UNOBSERVED,
                SabrProofAudit.inspect(first, selected, body));
    }

    @Test
    public void rejectsTruncatedAbsentOrAmbiguousFieldsWithoutAffectingPlayback() {
        final var sample = sample();
        SabrProofAudit.issued(sample, "Bg==");
        for (final byte[] body : new byte[][]{
                bytes(), bytes(154, 1, 3, 18, 1), bytes(154, 1, 0),
                bytes(154, 1, 6, 18, 1, 6, 18, 1, 6),
                bytes(154, 1, 3, 18, 1, 6, 154, 1, 3, 18, 1, 6)}) {
            assertEquals(SabrProofAudit.Path.BODY_INVALID,
                    SabrProofAudit.inspect(sample, bytes(6), body));
        }
    }

    @Test
    public void distinguishesMissingStaleAndUnsentStateWithoutKeepingValues() throws IOException {
        final var session = new SabrSession(AUDIO);
        final byte[] initial = SabrWire.initialRequest(AUDIO, bytes(5), bytes(6));
        final var first = SabrRequestAudit.inspect(session, initial, -1);
        assertTrue(first.consistent());
        assertEquals(SabrRequestAudit.Path.ABSENT, first.cookie());
        assertEquals(SabrRequestAudit.Path.ABSENT, first.contexts());
        session.policy(bytes(58, 2, 77, 78));
        session.contextUpdate(bytes(8, 5, 16, 4, 26, 2, 65, 66, 32, 1, 40, 1));
        session.contextUpdate(bytes(8, 6, 16, 1, 26, 1, 67, 32, 0, 40, 1));
        final byte[] body = SabrWire.request(AUDIO, bytes(5), bytes(6),
                session, 67900, null, 73343);
        final var observed = SabrRequestAudit.inspect(session, body, 73343);
        assertTrue(observed.consistent());
        assertEquals(SabrRequestAudit.Path.MATCH, observed.contexts());
        assertEquals(SabrRequestAudit.Path.MATCH, observed.cookie());
        assertEquals(73343, observed.elapsedMs());
        assertFalse(observed.details().contains("65"));
        assertFalse(observed.details().contains("77"));
        assertFalse(SabrRequestAudit.inspect(session, initial, -1).consistent());
        assertFalse(SabrRequestAudit.inspect(session, body, 67900).consistent());
        session.policy(bytes(58, 1, 79));
        assertEquals(SabrRequestAudit.Path.MISMATCH,
                SabrRequestAudit.inspect(session, body, 73343).cookie());
        session.contextUpdate(bytes(8, 5, 16, 4, 26, 2, 66, 65, 32, 1, 40, 1));
        assertEquals(SabrRequestAudit.Path.MISMATCH,
                SabrRequestAudit.inspect(session, body, 73343).contexts());
        session.resetPolicy();
        assertTrue(SabrRequestAudit.inspect(session, initial, -1).consistent());
    }

    @Test
    public void duplicateAndMalformedStateFieldsAreNeverReportedAsMatches() {
        final var session = new SabrSession(AUDIO);
        for (final byte[] body : new byte[][]{
                bytes(10, 0, 154, 1, 4, 26, 0, 26, 0),
                bytes(10, 6, 160, 2, 0, 160, 2, 1, 154, 1, 0),
                bytes(10, 0, 154, 1, 3, 42, 1, 8),
                bytes(10, 0, 154, 1, 2, 48, 5),
                bytes(10, 0, 154, 1, 0, 154, 1, 0)}) {
            assertFalse(SabrRequestAudit.inspect(session, body, -1).consistent());
        }
    }

    @Test
    public void requiresTheWriteCallbackAndTheExactRequestLength() {
        final var trace = new SabrCallTrace();
        trace.inspect(SabrProofAudit.Path.MATCH, 13);
        assertFalse(trace.fullWrite());
        assertTrue(trace.proofInfo().contains("bodyWrite=UNOBSERVED"));
        final var call = mock(Call.class);
        trace.requestBodyEnd(call, 12);
        assertFalse(trace.fullWrite());
        assertTrue(trace.proofInfo().contains("bodyWrite=SIZE_MISMATCH"));
        trace.requestBodyEnd(call, 13);
        assertTrue(trace.fullWrite());
        assertTrue(trace.proofInfo().contains("bodyWrite=COMPLETE"));
    }
}

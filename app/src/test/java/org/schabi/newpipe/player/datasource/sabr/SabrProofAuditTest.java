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

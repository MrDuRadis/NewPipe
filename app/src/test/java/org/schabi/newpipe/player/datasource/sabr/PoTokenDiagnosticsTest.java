// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;
import org.schabi.newpipe.extractor.services.youtube.stream.SabrData;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

public final class PoTokenDiagnosticsTest {
    @Test
    public void reportsRelativeAgeAndSignedLocalRemainingTime() {
        final var proof = new PoTokenDiagnostics(PoTokenDiagnostics.Origin.REUSED,
                1000000000L, 2000L);
        final var first = proof.snapshot(1500000000L, 1800L);
        assertEquals(500L, first.ageMs());
        assertEquals(Long.valueOf(200L), first.localRemainingMs());
        assertEquals(PoTokenDiagnostics.Origin.REUSED, first.origin());
        assertEquals(PoTokenDiagnostics.WebViewIntegrityConfig.NOT_MEASURED,
                first.webViewIntegrityConfig());

        final var expired = proof.snapshot(2000000000L, 2300L);
        assertEquals(1000L, expired.ageMs());
        assertEquals(Long.valueOf(-300L), expired.localRemainingMs());

        final var unknown = new PoTokenDiagnostics(PoTokenDiagnostics.Origin.RECOVERED,
                1000000000L, null).snapshot(0, 0);
        assertEquals(-1L, unknown.ageMs());
        assertNull(unknown.localRemainingMs());
    }

    @Test
    public void preservesConfigurationRatherThanAnAttestationVerdict() {
        for (final var configuration : PoTokenDiagnostics.WebViewIntegrityConfig.values()) {
            final var proof = new PoTokenDiagnostics(PoTokenDiagnostics.Origin.FRESH,
                    1000000000L, 2000L, configuration);
            assertEquals(configuration, proof.snapshot(1500000000L, 1800L)
                    .webViewIntegrityConfig());
        }
    }

    @Test
    public void doesNotPersistProcessLocalClockObservations() throws Exception {
        final var proof = new PoTokenDiagnostics(PoTokenDiagnostics.Origin.FRESH,
                1000000000L, 2000L);
        final var original = new SabrData("fixture-config", 1, "fixture-version", proof);
        final var bytes = new ByteArrayOutputStream();
        try (var output = new ObjectOutputStream(bytes)) {
            output.writeObject(original);
        }
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            final var restored = (SabrData) input.readObject();
            assertEquals(original, restored);
            assertNull(restored.getProofDiagnostics());
        }
    }
}

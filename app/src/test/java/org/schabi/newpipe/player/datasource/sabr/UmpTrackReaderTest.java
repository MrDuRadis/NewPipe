/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;

public final class UmpTrackReaderTest {
    static final SabrTrack AUDIO = new SabrTrack("v", 42, 0, "", true, 1, "x");

    static byte[] bytes(final int... values) {
        final byte[] result = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = (byte) values[i];
        }
        return result;
    }

    private static UmpTrackReader reader(final int... input) {
        return new UmpTrackReader(new ByteArrayInputStream(bytes(input)), AUDIO);
    }

    private static byte[] drain(final UmpTrackReader reader) throws IOException {
        final ByteArrayOutputStream result = new ByteArrayOutputStream();
        final byte[] buffer = new byte[4];
        assertEquals(0, reader.read(buffer, 0, 0));
        int count;
        while ((count = reader.read(buffer, 1, 2)) != -1) {
            result.write(buffer, 1, count);
        }
        assertEquals(-1, reader.read(buffer, 0, 1));
        return result.toByteArray();
    }

    @Test
    public void selectsOneTrackAcrossInterleavedPartsAndReusedIds() throws IOException {
        assertArrayEquals(bytes(1, 2, 3, 4, 5), drain(reader(
                58, 2, 8, 1,
                20, 9, 8, 7, 18, 1, 'v', 24, 42, 112, 4,
                20, 7, 8, 8, 18, 1, 'v', 24, 43,
                21, 4, 7, 1, 2, 3,
                21, 2, 8, 90, 22, 1, 8,
                21, 2, 7, 4, 22, 1, 7,
                20, 9, 8, 7, 18, 1, 'v', 106, 2, 8, 42,
                21, 2, 7, 5, 22, 1, 7)));
    }

    @Test
    public void reportsConfirmedProtectionWithoutChangingMedia() throws IOException {
        final UmpTrackReader source = reader(58, 4, 8, 1, 16, 2,
                20, 7, 8, 1, 18, 1, 'v', 24, 42,
                21, 2, 1, 17, 22, 1, 1);
        assertArrayEquals(bytes(17), drain(source));
        assertTrue(source.diagnostics().contains("STREAM_PROTECTION(status=1 maxRetries=2)"));
    }

    @Test
    public void distinguishesAttestationRequirementFromMalformedStatus() {
        final UmpTrackReader source = reader(58, 4, 8, 3, 16, 10);
        final var error = assertThrows(UmpTrackReader.ProtectionException.class,
                () -> drain(source));
        assertTrue(error.attestationRequired);
        assertTrue(source.diagnostics().contains("outcome=ATTESTATION_REQUIRED"));
        assertTrue(source.diagnostics().contains("STREAM_PROTECTION(status=3 maxRetries=10)"));
    }

    @Test
    public void missingOrMalformedProtectionIsTerminal() {
        for (final int[] payload : new int[][]{
                {58, 0}, {58, 1, 8}, {58, 2, 8}, {58, 4, 8, 1, 8, 2}}) {
            final UmpTrackReader source = reader(payload);
            assertThrows(UmpTrackReader.ProtectionException.class, () -> drain(source));
            assertTrue(source.diagnostics().contains("outcome=PROTECTION_UNCONFIRMED"));
        }
    }

    @Test
    public void decodesAllPrefixWidthsAndSkipsUnknownParts() throws IOException {
        assertArrayEquals(bytes(17), drain(reader(
                128, 2, 1, 99,
                192, 0, 2, 1, 99,
                224, 0, 0, 1, 1, 99,
                240, 0, 0, 0, 32, 1, 99,
                20, 7, 8, 1, 18, 1, 'v', 24, 42,
                21, 2, 1, 17, 22, 1, 1)));
    }

    @Test
    public void streamsBeforeEndAndReportsTruncation() throws IOException {
        final UmpTrackReader source = reader(20, 7, 8, 1, 18, 1, 'v', 24, 42, 21, 3, 1, 99);
        final byte[] buffer = new byte[2];
        assertEquals(1, source.read(buffer, 0, 2));
        assertEquals(99, buffer[0]);
        assertThrows(IOException.class, () -> source.read(buffer, 0, 2));
    }

    private static void rejects(final int... input) {
        assertThrows(IOException.class, () -> drain(reader(input)));
    }

    @Test
    public void rejectsUnknownIdsMissingEndsAndSizeMismatch() {
        rejects(21, 2, 1, 22);
        rejects(22, 1, 1);
        rejects(20, 7, 8, 1, 18, 1, 'v', 24, 42, 21, 2, 1, 10);
        rejects(20, 9, 8, 1, 18, 1, 'v', 24, 42, 112, 2, 21, 2, 1, 10, 22, 1, 1);
        rejects(20, 9, 8, 1, 18, 1, 'v', 24, 42, 112, 1, 21, 3, 1, 10, 11, 22, 1, 1);
        rejects(20, 7, 8, 1, 18, 1, 'v', 24, 42,
                20, 7, 8, 1, 18, 1, 'v', 24, 43, 21, 2, 1, 22, 22, 1, 1);
    }

    @Test
    public void rejectsWrongVideoVariantConflictingFormatAndCompression() {
        rejects(20, 7, 8, 1, 18, 1, 'b', 24, 42, 21, 2, 1, 10, 22, 1, 1);
        rejects(20, 10, 8, 1, 18, 1, 'v', 24, 42, 42, 1, 'x', 21, 2, 1, 10, 22, 1, 1);
        rejects(20, 11, 8, 1, 18, 1, 'v', 24, 42, 106, 2, 8, 43, 21, 2, 1, 10, 22, 1, 1);
        rejects(20, 9, 8, 1, 18, 1, 'v', 24, 42, 56, 1, 21, 2, 1, 10, 22, 1, 1);
    }

    @Test
    public void stopsOnSessionControlsEvenAfterCompleteMedia() {
        for (final int type : new int[]{43, 44, 45, 46, 58}) {
            rejects(20, 7, 8, 1, 18, 1, 'v', 24, 42, 21, 2, 1, 10, 22, 1, 1, type, 0);
        }
        rejects(20, 7, 8, 1, 18, 1, 'v', 24, 42, 21, 2, 1, 10, 22, 1, 1, 58, 2, 8, 3);
    }

    @Test
    public void rejectsOversizeAndTruncatedFields() {
        rejects(20, 240, 255, 255, 255, 255);
        rejects(20, 240, 1, 0, 1, 0);
        rejects(20, 192, 1);
        rejects(20, 1, 8);
    }

    @Test
    public void distinguishesEmptyControlOnlyAndUnfinishedTrackResponses() throws IOException {
        final UmpTrackReader empty = reader();
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(empty));
        assertTrue(empty.diagnostics().contains("outcome=EMPTY parts=0"));

        final UmpTrackReader control = reader(35, 0, 99, 2, 123, 123);
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(control));
        final String report = control.diagnostics();
        assertTrue(report.contains("outcome=NO_SELECTED_HEADER parts=2"));
        assertTrue(report.contains("mediaBytes=0 selectedHeaders=0"));
        assertTrue(report.contains("partSample=35:0,99:2"));
        assertTrue(!report.contains("123"));

        final UmpTrackReader other = reader(
                20, 7, 8, 1, 18, 1, 'v', 24, 43, 21, 2, 1, 90, 22, 1, 1);
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(other));
        assertTrue(other.diagnostics().contains("otherHeaders=1"));
        assertTrue(other.diagnostics().contains("itagSample=43"));

        final UmpTrackReader missingEnd = reader(
                20, 7, 8, 1, 18, 1, 'v', 24, 42, 21, 2, 1, 10);
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(missingEnd));
        assertTrue(missingEnd.diagnostics().contains("outcome=MISSING_END"));
        assertTrue(missingEnd.diagnostics().contains("mediaBytes=1 selectedHeaders=1"));
        assertTrue(missingEnd.diagnostics().contains("selectedEnds=0"));
    }

    @Test
    public void describesKnownControlMessagesWithoutExportingOpaqueValues() {
        final UmpTrackReader control = reader(
                57, 14, 8, 13, 16, 1, 26, 4, 's', 'e', 'c', 'r', 32, 1, 40, 2,
                67, 2, 8, 7,
                35, 9, 8, 22, 32, 33, 58, 1, 'x', 72, 0);
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(control));
        final String report = control.diagnostics();
        assertTrue(report.contains("CONTEXT_UPDATE(type=13 scope=1 sendByDefault=true "
                + "writePolicy=2 valuePresent=true)"));
        assertTrue(report.contains("SNACKBAR(id=7)"));
        assertTrue(report.contains("NEXT_POLICY(audioMs=22"));
        assertTrue(report.contains("backoffMs=33 cookiePresent=true sendInitial=false)"));
        assertTrue(!report.contains("secr"));
        assertTrue(report.contains("mediaBytes=0"));
    }

    @Test
    public void keepsUnknownAndMalformedIgnoredControlsDiagnosticOnly() {
        final UmpTrackReader control = reader(57, 1, 26, 67, 1, 8, 99, 0);
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(control));
        final String report = control.diagnostics();
        assertTrue(report.contains("controls=57:INVALID_METADATA,67:INVALID_METADATA"));
        assertTrue(report.contains("outcome=NO_SELECTED_HEADER parts=3"));
    }

    @Test
    public void boundsControlSamplesWithoutChangingTheEndOfResponse() {
        final UmpTrackReader control = reader(67, 2, 8, 1, 67, 2, 8, 2, 67, 2, 8, 3,
                67, 2, 8, 4, 67, 2, 8, 5, 67, 2, 8, 6, 67, 2, 8, 7);
        assertThrows(UmpTrackReader.IncompleteTrackException.class, () -> drain(control));
        final String report = control.diagnostics();
        assertTrue(report.contains("SNACKBAR(id=6),..."));
        assertTrue(!report.contains("SNACKBAR(id=7)"));
        assertTrue(report.contains("outcome=NO_SELECTED_HEADER parts=7"));
    }

    @Test
    public void honoursThreadInterruption() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> drain(reader()));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void encodesInitialAudioRequestWithSeparateConfigAndToken() throws IOException {
        assertArrayEquals(bytes(
                10, 6, 224, 1, 0, 192, 2, 1,
                42, 1, 11,
                130, 1, 2, 8, 42,
                154, 1, 12, 10, 7, 128, 1, 1, 138, 1, 1, 'x', 18, 1, 22),
                SabrWire.initialRequest(AUDIO, bytes(11), bytes(22)));
    }

    @Test
    public void requiresBothConfigAndToken() {
        assertThrows(IOException.class, () -> SabrWire.initialRequest(AUDIO, bytes(), bytes(1)));
        assertThrows(IOException.class, () -> SabrWire.initialRequest(AUDIO, bytes(1), bytes()));
    }
}

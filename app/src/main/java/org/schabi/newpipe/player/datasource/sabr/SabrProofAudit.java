// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import com.google.protobuf.CodedInputStream;

import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.WeakHashMap;

import okio.ByteString;

/** Read-only comparison of opaque values. This cannot determine server acceptance. */
public final class SabrProofAudit {
    enum Path {
        UNOBSERVED, PROVIDER_UNREADABLE, SOURCE_MISMATCH, BODY_INVALID, BODY_MISMATCH, MATCH
    }

    // Neither the extraction nor its existing proof is kept alive by the observation.
    // Key by the per-extraction diagnostics, never by the latest player or video ID.
    private static final WeakHashMap<PoTokenDiagnostics, WeakReference<String>> ISSUED =
            new WeakHashMap<>();

    private SabrProofAudit() { }

    public static synchronized void issued(final PoTokenDiagnostics diagnostics,
                                           final String streamingProof) {
        ISSUED.put(diagnostics, new WeakReference<>(streamingProof));
    }

    static synchronized void reset() {
        ISSUED.clear();
    }

    @Nullable
    private static synchronized String original(@Nullable final PoTokenDiagnostics diagnostics) {
        final var value = ISSUED.get(diagnostics);
        return value == null ? null : value.get();
    }

    // Only inspect the locally encoded buffer. Never read or replay a request body.
    static Path inspect(@Nullable final PoTokenDiagnostics diagnostics,
                        final byte[] selected, final byte[] body) {
        try {
            final byte[] context = single(body, 19);
            final byte[] encoded = context == null ? null : single(context, 2);
            if (encoded == null || encoded.length == 0) {
                return Path.BODY_INVALID;
            }
            if (!Arrays.equals(encoded, selected)) {
                return Path.BODY_MISMATCH;
            }
            final String value = original(diagnostics);
            if (value == null) {
                return Path.UNOBSERVED;
            }
            final ByteString issued = ByteString.decodeBase64(value);
            if (issued == null || issued.size() == 0) {
                return Path.PROVIDER_UNREADABLE;
            }
            return issued.size() == selected.length
                    && issued.rangeEquals(0, selected, 0, selected.length)
                    ? Path.MATCH : Path.SOURCE_MISMATCH;
        } catch (final IOException | RuntimeException ignored) {
            // Diagnostics must not change playback or export exception text.
            return Path.BODY_INVALID;
        }
    }

    @Nullable
    static byte[] single(final byte[] message, final int field) throws IOException {
        final var input = CodedInputStream.newInstance(message);
        byte[] value = null;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if ((tag >>> 3) == field) {
                if ((tag & 7) != 2 || value != null) {
                    throw new IOException("Ambiguous SABR field");
                }
                value = input.readByteArray();
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return value;
    }
}

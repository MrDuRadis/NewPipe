// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import com.google.protobuf.CodedInputStream;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;

/**
 * Observe the outgoing protobuf before the write. Retain no opaque data or identifiers.
 *
 * @param cookie comparison with the playback cookie held by the loader
 * @param contexts comparison of both sent and withheld session contexts
 * @param clock comparison with the optional elapsed time for this request
 * @param elapsedMs decoded session duration in milliseconds, or -1 when unavailable
 * @param rate comparison with the player speed sampled for this request
 * @param playbackRate decoded playback rate, or -1 when absent
 */
record SabrRequestAudit(Path cookie, Path contexts, Path clock, long elapsedMs,
                        Path rate, float playbackRate) {
    enum Path {
        UNOBSERVED, ABSENT, MATCH, EMPTY_MATCH, MISMATCH, INVALID
    }

    static final SabrRequestAudit NONE = unknown(Path.UNOBSERVED);

    private static SabrRequestAudit unknown(final Path path) {
        return new SabrRequestAudit(path, path, path, -1, path, -1);
    }

    static SabrRequestAudit inspect(final SabrSession session, final byte[] body,
                                    final long expectedMs) {
        return inspect(session, body, new SabrWire.Timing(expectedMs, -1));
    }

    static SabrRequestAudit inspect(final SabrSession session, final byte[] body,
                                    final SabrWire.Timing expected) {
        try {
            final byte[] state = SabrProofAudit.single(body, 1);
            final byte[] context = SabrProofAudit.single(body, 19);
            if (state == null || context == null) {
                return unknown(Path.INVALID);
            }
            final byte[] encoded = SabrProofAudit.single(context, 3);
            final Path cookie = compare(Arrays.equals(session.cookie(), encoded), encoded == null);
            final boolean empty = cookie == Path.MATCH && encoded != null && encoded.length == 0;
            final Path contexts = checkContexts(context, session.contexts());
            final long elapsed = number(state, 36);
            final Path clock = compare(elapsed == expected.elapsedMs(), elapsed < 0);
            final float speed = readSpeed(state);
            final Path rate = compare(speed == expected.playbackRate(), speed < 0);
            return new SabrRequestAudit(empty ? Path.EMPTY_MATCH : cookie,
                    contexts, clock, elapsed, rate, speed);
        } catch (final IOException | RuntimeException ignored) {
            // Diagnostics must never alter playback or disclose a parse error.
            return unknown(Path.INVALID);
        }
    }

    private static Path compare(final boolean matches, final boolean absent) {
        if (!matches) {
            return Path.MISMATCH;
        }
        return absent ? Path.ABSENT : Path.MATCH;
    }

    private static float readSpeed(final byte[] message) throws IOException {
        final var input = CodedInputStream.newInstance(message);
        float speed = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if ((tag >>> 3) == 35) {
                if (tag != 285 || speed >= 0) {
                    throw new IOException("Ambiguous SABR playback rate");
                }
                speed = input.readFloat();
                if (!(speed > 0 && speed < Float.POSITIVE_INFINITY)) {
                    throw new IOException("Invalid SABR playback rate");
                }
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return speed;
    }

    static long number(final byte[] message, final int field) throws IOException {
        final var input = CodedInputStream.newInstance(message);
        long value = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if ((tag >>> 3) == field) {
                if ((tag & 7) != 0 || value >= 0) {
                    throw new IOException("Ambiguous SABR number");
                }
                value = input.readInt64();
                if (value < 0) {
                    throw new IOException("Invalid SABR number");
                }
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return value;
    }

    // Verify both the entries sent in field 5 and those only listed as unsent in field 6.
    private static Path checkContexts(final byte[] message,
                                      final Map<Integer, SabrSession.Context> expected)
            throws IOException {
        final var input = CodedInputStream.newInstance(message);
        final var seen = new HashSet<Integer>();
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 42) {
                final byte[] item = input.readByteArray();
                final long number = number(item, 1);
                if (number <= 0 || number > Integer.MAX_VALUE) {
                    return Path.INVALID;
                }
                final int type = (int) number;
                final var context = expected.get(type);
                if (context == null || !context.send || !seen.add(type)
                        || !Arrays.equals(context.value, SabrProofAudit.single(item, 2))) {
                    return Path.MISMATCH;
                }
            } else if (tag == 48) {
                final int type = input.readInt32();
                final var context = expected.get(type);
                if (context == null || context.send || !seen.add(type)) {
                    return Path.MISMATCH;
                }
            } else if ((tag >>> 3) == 5 || (tag >>> 3) == 6) {
                return Path.INVALID;
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return compare(seen.size() == expected.size(), expected.isEmpty());
    }

    boolean consistent() {
        return (valid(cookie) || cookie == Path.EMPTY_MATCH)
                && valid(contexts) && valid(clock) && valid(rate);
    }

    private static boolean valid(final Path path) {
        return path == Path.MATCH || path == Path.ABSENT;
    }

    String details() {
        return " cookiePath=" + cookie + " contextPath=" + contexts
                + " clockPath=" + clock + " abrElapsedMs=" + elapsedMs
                + " ratePath=" + rate + " abrRate=" + playbackRate;
    }
}

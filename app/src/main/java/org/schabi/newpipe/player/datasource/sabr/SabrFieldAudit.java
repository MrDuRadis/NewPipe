// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import static org.schabi.newpipe.player.datasource.sabr.SabrProofAudit.single;
import static org.schabi.newpipe.player.datasource.sabr.SabrRequestAudit.number;

import com.google.protobuf.CodedInputStream;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Compare the emitted VOD fields with the loader snapshot before POST. Only this enum
 * leaves the comparison. The proof, session cookie, contexts and timing have separate checks.
 */
enum SabrFieldAudit {
    UNOBSERVED, MATCH, STATE, CLIENT, CONFIG, SELECTION, INITIALIZATION, RANGE, INVALID;

    static SabrFieldAudit inspect(final byte[] body, final SabrTrack track,
                                  final byte[] config, final SabrSession session,
                                  final long playerTimeMs, final SabrTrackBuffers.Snapshot peer) {
        try {
            final byte[] state = single(body, 1);
            if (state == null || number(state, 28) != playerTimeMs
                    || number(state, 40) != (track.audio ? 1 : 2)) {
                return STATE;
            }
            final byte[] context = single(body, 19);
            final byte[] client = context == null ? null : single(context, 1);
            if (client == null || number(client, 16) != track.clientId
                    || !Arrays.equals(single(client, 17), utf8(track.clientVersion))) {
                return CLIENT;
            }
            if (!Arrays.equals(config, single(body, 5))) {
                return CONFIG;
            }
            if (!format(single(body, track.audio ? 16 : 17), track)
                    || !format(single(body, track.audio ? 17 : 16),
                            peer == null ? null : peer.track)) {
                return SELECTION;
            }
            return buffers(body, new SabrTrackBuffers.Snapshot(track, session),
                    session.initialized(), peer);
        } catch (final IOException | RuntimeException ignored) {
            return INVALID;
        }
    }

    private static byte[] utf8(final String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean format(final byte[] data, final SabrTrack track) throws IOException {
        if (data == null || track == null) {
            return data == null && track == null;
        }
        return number(data, 1) == track.itag
                && number(data, 2) == (track.lastModified == 0 ? -1 : track.lastModified)
                && Arrays.equals(single(data, 3), track.xtags.isEmpty() ? null : utf8(track.xtags));
    }

    private static SabrFieldAudit buffers(final byte[] body, final SabrTrackBuffers.Snapshot own,
                                          final boolean initialized,
                                          final SabrTrackBuffers.Snapshot peer) throws IOException {
        final var input = CodedInputStream.newInstance(body);
        boolean ownInit = initialized;
        boolean ownRange = own.lastSegment > 0;
        boolean peerInit = peer != null && peer.lastSegment > 0;
        boolean peerRange = peerInit;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 18) {
                final byte[] id = input.readByteArray();
                if (ownInit && format(id, own.track)) {
                    ownInit = false;
                } else if (peerInit && format(id, peer.track)) {
                    peerInit = false;
                } else {
                    return INITIALIZATION;
                }
            } else if (tag == 26) {
                final byte[] range = input.readByteArray();
                if (ownRange && matches(range, own)) {
                    ownRange = false;
                } else if (peerRange && matches(range, peer)) {
                    peerRange = false;
                } else {
                    return RANGE;
                }
            } else if ((tag >>> 3) == 2 || (tag >>> 3) == 3) {
                return INVALID;
            } else {
                SabrWire.skip(input, tag);
            }
        }
        if (ownInit || peerInit) {
            return INITIALIZATION;
        }
        return ownRange || peerRange ? RANGE : MATCH;
    }

    private static boolean matches(final byte[] range, final SabrTrackBuffers.Snapshot expected)
            throws IOException {
        final byte[] time = single(range, 6);
        final long duration = expected.endMs - expected.startMs;
        return format(single(range, 1), expected.track)
                && number(range, 2) == expected.startMs && number(range, 3) == duration
                && number(range, 4) == expected.firstSegment
                && number(range, 5) == expected.lastSegment
                && time != null && number(time, 1) == expected.startMs
                && number(time, 2) == duration && number(time, 3) == 1000;
    }
}

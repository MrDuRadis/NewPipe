/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Minimal protobuf fields for one on-demand track, based on the public schema
 * at https://github.com/LuanRT/googlevideo/tree/main/protos/video_streaming.
 */
final class SabrWire {
    private SabrWire() {
    }

    static final class Header {
        int id = -1;
        int itag = -1;
        String videoId;
        long lastModified = -1;
        String xtags;
        long length = -1;
        boolean compressed;
        boolean initialization;
        int number = -1;
        long startMs;
        long durationMs;
        boolean partial;
    }

    // SabrRedirect.url (field 1). Reject ambiguous targets, including duplicate fields.
    static String redirect(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        if (input.readTag() != 10) {
            throw new IOException("Missing SABR redirect URL");
        }
        final String url = input.readStringRequireUtf8();
        if (url.isEmpty() || !input.isAtEnd()) {
            throw new IOException("Invalid SABR redirect message");
        }
        return url;
    }

    static Header header(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        final Header result = new Header();
        boolean hasStart = false;
        boolean hasDuration = false;
        byte[] timeRange = null;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 8: // header_id
                    result.id = input.readUInt32();
                    break;
                case 18: // video_id
                    result.videoId = input.readStringRequireUtf8();
                    break;
                case 24: // itag
                    setItag(result, input.readInt32());
                    break;
                case 32:
                    setLastModified(result, input.readUInt64());
                    break;
                case 42:
                    setXtags(result, input.readStringRequireUtf8());
                    break;
                case 56: // compression_type
                    result.compressed = input.readInt32() != 0;
                    break;
                case 64:
                    result.initialization = input.readBool();
                    break;
                case 72:
                    result.number = input.readInt32();
                    break;
                case 88:
                    result.startMs = input.readInt64();
                    hasStart = true;
                    break;
                case 96:
                    result.durationMs = input.readInt64();
                    hasDuration = true;
                    break;
                case 122:
                    timeRange = input.readByteArray();
                    break;
                case 136:
                case 144:
                    result.partial |= input.readInt64() != 0;
                    break;
                case 106: // format_id
                    readFormat(result, CodedInputStream.newInstance(input.readByteArray()));
                    break;
                case 112: // segment_length_bytes
                    result.length = input.readInt64();
                    if (result.length < 0) {
                        throw new IOException("Invalid UMP segment length");
                    }
                    break;
                default:
                    skip(input, tag);
                    break;
            }
        }
        // Proto2 presence matters even for zero. Never let field order decide a range.
        if (timeRange != null && (!hasStart || !hasDuration)) {
            readTimeRange(result, CodedInputStream.newInstance(timeRange), hasStart, hasDuration);
        }
        if (result.itag <= 0) {
            throw new IOException("Missing media format");
        }
        return result;
    }

    private static void readTimeRange(final Header header, final CodedInputStream input,
                                      final boolean hasStart, final boolean hasDuration)
            throws IOException {
        long start = 0;
        long duration = 0;
        int scale = 0;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 8:
                    start = input.readInt64();
                    break;
                case 16:
                    duration = input.readInt64();
                    break;
                case 24:
                    scale = input.readInt32();
                    break;
                default:
                    skip(input, tag);
                    break;
            }
        }
        if (!hasStart) {
            header.startMs = milliseconds(start, scale, false);
        }
        if (!hasDuration) {
            header.durationMs = milliseconds(duration, scale, true);
        }
    }

    private static long milliseconds(final long ticks, final int scale, final boolean roundUp)
            throws IOException {
        if (ticks < 0 || scale <= 0) {
            throw new IOException("Invalid UMP time range");
        }
        final long seconds = ticks / scale;
        final long fraction = (ticks % scale * 1000 + (roundUp ? scale - 1L : 0)) / scale;
        if (seconds > (Long.MAX_VALUE - fraction) / 1000) {
            throw new IOException("UMP time range overflow");
        }
        return seconds * 1000 + fraction;
    }

    private static void setItag(final Header header, final int value) throws IOException {
        if (value <= 0 || (header.itag != -1 && header.itag != value)) {
            throw new IOException("Ambiguous UMP media format");
        }
        header.itag = value;
    }

    private static void setLastModified(final Header header, final long value) throws IOException {
        if (value < 0 || (header.lastModified != -1 && header.lastModified != value)) {
            throw new IOException("Ambiguous UMP format timestamp");
        }
        header.lastModified = value;
    }

    private static void setXtags(final Header header, final String value) throws IOException {
        if (header.xtags != null && !header.xtags.equals(value)) {
            throw new IOException("Ambiguous UMP track tags");
        }
        header.xtags = value;
    }

    static void readFormat(final Header header, final CodedInputStream input)
            throws IOException {
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                setItag(header, input.readInt32());
            } else if (tag == 16) {
                setLastModified(header, input.readUInt64());
            } else if (tag == 26) {
                setXtags(header, input.readStringRequireUtf8());
            } else {
                skip(input, tag);
            }
        }
    }

    enum ProtectionStatus {
        CONFIRMED, PENDING, REQUIRED
    }

    static ProtectionStatus protectionStatus(final byte[] bytes) throws IOException {
        ProtectionStatus status = null;
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                if (status != null) {
                    throw new IOException("Duplicate SABR protection status");
                }
                // Pending is not a confirmation or a request to renew credentials.
                status = switch (input.readInt32()) {
                    case 1 -> ProtectionStatus.CONFIRMED;
                    case 2 -> ProtectionStatus.PENDING;
                    case 3 -> ProtectionStatus.REQUIRED;
                    default -> throw new IOException("SABR access not confirmed");
                };
            } else {
                skip(input, tag);
            }
        }
        if (status == null) {
            throw new IOException("Missing SABR protection status");
        }
        return status;
    }

    static void skip(final CodedInputStream input, final int tag) throws IOException {
        if (!input.skipField(tag)) {
            throw new IOException("Unexpected protobuf end group");
        }
    }

    private interface Fields {
        void write(CodedOutputStream output) throws IOException;
    }

    private static byte[] encode(final Fields fields) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final CodedOutputStream output = CodedOutputStream.newInstance(bytes);
        fields.write(output);
        output.flush();
        return bytes.toByteArray();
    }

    static byte[] initialRequest(final SabrTrack track, final byte[] config,
                                 final byte[] token) throws IOException {
        return request(track, config, token, new SabrSession(track), 0);
    }

    static byte[] request(final SabrTrack track, final byte[] config, final byte[] token,
                          final SabrSession session, final long playerTimeMs) throws IOException {
        return request(track, config, token, session, playerTimeMs, null);
    }

    private static byte[] formatId(final SabrTrack track) throws IOException {
        return encode(out -> {
            out.writeInt32(1, track.itag);
            if (track.lastModified > 0) {
                out.writeUInt64(2, track.lastModified);
            }
            if (!track.xtags.isEmpty()) {
                out.writeString(3, track.xtags);
            }
        });
    }

    private static byte[] range(final byte[] format, final long startMs, final long endMs,
                                final int firstSegment, final int lastSegment) throws IOException {
        return encode(range -> {
            range.writeByteArray(1, format);
            range.writeInt64(2, startMs);
            range.writeInt64(3, endMs - startMs);
            range.writeInt32(4, firstSegment);
            range.writeInt32(5, lastSegment);
            range.writeByteArray(6, encode(time -> {
                time.writeInt64(1, startMs);
                time.writeInt64(2, endMs - startMs);
                time.writeInt32(3, 1000);
            }));
        });
    }

    static byte[] request(final SabrTrack track, final byte[] config, final byte[] token,
                          final SabrSession session, final long playerTimeMs,
                          final SabrTrackBuffers.Snapshot peer) throws IOException {
        return request(track, config, token, session, playerTimeMs, peer, -1);
    }

    record Timing(long elapsedMs, float playbackRate) {
        static final Timing OMIT = new Timing(-1, -1);
    }

    static byte[] request(final SabrTrack track, final byte[] config, final byte[] token,
                          final SabrSession session, final long playerTimeMs,
                          final SabrTrackBuffers.Snapshot peer, final long elapsedWallMs)
            throws IOException {
        return request(track, config, token, session, playerTimeMs, peer,
                new Timing(elapsedWallMs, -1));
    }

    static byte[] request(final SabrTrack track, final byte[] config, final byte[] token,
                          final SabrSession session, final long playerTimeMs,
                          final SabrTrackBuffers.Snapshot peer, final Timing timing)
            throws IOException {
        if (config.length == 0 || token.length == 0) {
            throw new IOException("Missing SABR configuration or token");
        }
        final byte[] format = formatId(track);
        final byte[] companion = peer == null ? null : formatId(peer.track);
        final byte[] client = encode(out -> {
            out.writeInt32(16, track.clientId);
            out.writeString(17, track.clientVersion);
        });
        return encode(out -> {
            out.writeByteArray(1, encode(state -> {
                state.writeInt64(28, playerTimeMs);
                if (timing.playbackRate() > 0
                        && timing.playbackRate() < Float.POSITIVE_INFINITY) {
                    state.writeFloat(35, timing.playbackRate());
                }
                if (timing.elapsedMs() >= 0) {
                    state.writeInt64(36, timing.elapsedMs());
                }
                state.writeInt32(40, track.audio ? 1 : 2);
            }));
            if (session.initialized()) {
                out.writeByteArray(2, format);
            }
            if (peer != null && peer.lastSegment > 0) {
                out.writeByteArray(2, companion);
            }
            if (session.lastSegment() > 0) {
                out.writeByteArray(3, range(format, session.startMs(), session.endMs(),
                        session.firstSegment(), session.lastSegment()));
            }
            if (peer != null && peer.lastSegment > 0) {
                out.writeByteArray(3, range(companion, peer.startMs, peer.endMs,
                        peer.firstSegment, peer.lastSegment));
            }
            out.writeByteArray(5, config);
            // The enabled track mask still requests only this loader's media.
            // Fields 16 and 17 describe the player's actual audio/video selection.
            if (track.audio || peer != null) {
                out.writeByteArray(16, track.audio ? format : companion);
            }
            if (!track.audio || peer != null) {
                out.writeByteArray(17, track.audio ? companion : format);
            }
            out.writeByteArray(19, encode(context -> {
                context.writeByteArray(1, client);
                context.writeByteArray(2, token);
                if (session.cookie() != null) {
                    context.writeByteArray(3, session.cookie());
                }
                for (final var entry : session.contexts().entrySet()) {
                    if (entry.getValue().send) {
                        context.writeByteArray(5, encode(item -> {
                            item.writeInt32(1, entry.getKey());
                            item.writeByteArray(2, entry.getValue().value);
                        }));
                    } else {
                        context.writeInt32(6, entry.getKey());
                    }
                }
            }));
        });
    }
}

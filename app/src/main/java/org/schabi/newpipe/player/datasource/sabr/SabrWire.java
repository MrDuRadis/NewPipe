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
    }

    static Header header(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        final Header result = new Header();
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
        if (result.itag <= 0) {
            throw new IOException("Missing media format");
        }
        return result;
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

    private static void readFormat(final Header header, final CodedInputStream input)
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

    static void checkProtection(final byte[] bytes) throws IOException {
        boolean confirmed = false;
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                confirmed = true;
                if (input.readInt32() != 1) {
                    throw new IOException("SABR access not confirmed");
                }
            } else {
                skip(input, tag);
            }
        }
        if (!confirmed) {
            throw new IOException("Missing SABR protection status");
        }
    }

    private static void skip(final CodedInputStream input, final int tag) throws IOException {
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
        if (config.length == 0 || token.length == 0) {
            throw new IOException("Missing SABR configuration or token");
        }
        final byte[] format = encode(out -> {
            out.writeInt32(1, track.itag);
            if (track.lastModified > 0) {
                out.writeUInt64(2, track.lastModified);
            }
            if (!track.xtags.isEmpty()) {
                out.writeString(3, track.xtags);
            }
        });
        final byte[] client = encode(out -> {
            out.writeInt32(16, track.clientId);
            out.writeString(17, track.clientVersion);
        });
        return encode(out -> {
            out.writeByteArray(1, encode(state -> {
                state.writeInt64(28, 0);
                state.writeInt32(40, track.audio ? 1 : 2);
            }));
            out.writeByteArray(5, config);
            out.writeByteArray(track.audio ? 16 : 17, format);
            out.writeByteArray(19, encode(context -> {
                context.writeByteArray(1, client);
                context.writeByteArray(2, token);
            }));
        });
    }
}

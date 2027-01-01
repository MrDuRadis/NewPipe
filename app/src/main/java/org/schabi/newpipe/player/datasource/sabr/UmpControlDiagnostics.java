/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import com.google.protobuf.CodedInputStream;

import java.io.IOException;

/**
 * Diagnostic-only interpretation of UMP control metadata.
 * Unknown fields and opaque values are skipped, never returned or reused.
 * Schema reference: https://github.com/LuanRT/googlevideo/tree/main/protos/video_streaming
 */
final class UmpControlDiagnostics {
    private UmpControlDiagnostics() {
    }

    static String describe(final int type, final byte[] payload) {
        final CodedInputStream input = CodedInputStream.newInstance(payload);
        try {
            return switch (type) {
                case 35 -> policy(input);
                case 57 -> context(input);
                case 67 -> snackbar(input);
                default -> type + ":UNKNOWN";
            };
        } catch (final IOException | RuntimeException error) {
            // Diagnostics must not change playback or disclose the parser's raw error message.
            return type + ":INVALID_METADATA";
        }
    }

    private static String context(final CodedInputStream input) throws IOException {
        int type = -1;
        int scope = -1;
        int writePolicy = -1;
        boolean valuePresent = false;
        String sendByDefault = "absent";
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 8:
                    type = input.readInt32();
                    break;
                case 16:
                    scope = input.readInt32();
                    break;
                case 26:
                    valuePresent = true;
                    SabrWire.skip(input, tag);
                    break;
                case 32:
                    sendByDefault = Boolean.toString(input.readBool());
                    break;
                case 40:
                    writePolicy = input.readInt32();
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        return "CONTEXT_UPDATE(type=" + type + " scope=" + scope
                + " sendByDefault=" + sendByDefault + " writePolicy=" + writePolicy
                + " valuePresent=" + valuePresent + ")";
    }

    private static String snackbar(final CodedInputStream input) throws IOException {
        int id = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                id = input.readInt32();
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return "SNACKBAR(id=" + id + ")";
    }

    private static String policy(final CodedInputStream input) throws IOException {
        int audioMs = -1;
        int videoMs = -1;
        int maxSinceMs = -1;
        int minAudioMs = -1;
        int minVideoMs = -1;
        int backoffMs = -1;
        boolean cookiePresent = false;
        String sendInitial = "absent";
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 8:
                    audioMs = input.readInt32();
                    break;
                case 16:
                    videoMs = input.readInt32();
                    break;
                case 24:
                    maxSinceMs = input.readInt32();
                    break;
                case 32:
                    backoffMs = input.readInt32();
                    break;
                case 40:
                    minAudioMs = input.readInt32();
                    break;
                case 48:
                    minVideoMs = input.readInt32();
                    break;
                case 58:
                    cookiePresent = true;
                    SabrWire.skip(input, tag);
                    break;
                case 72:
                    sendInitial = Boolean.toString(input.readBool());
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        return "NEXT_POLICY(audioMs=" + audioMs + " videoMs=" + videoMs
                + " minAudioMs=" + minAudioMs + " minVideoMs=" + minVideoMs
                + " maxSinceMs=" + maxSinceMs + " backoffMs=" + backoffMs
                + " cookiePresent=" + cookiePresent + " sendInitial=" + sendInitial + ")";
    }
}

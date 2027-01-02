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
                case 44 -> serverError(input);
                case 45 -> seek(input);
                case 46 -> "RELOAD(paramsPresent=" + hasPayload(input) + ")";
                case 47 -> playbackStart(input);
                case 52 -> "REQUEST_ID(tokenPresent=" + hasPayload(input) + ")";
                case 53 -> cancellation(input);
                case 59 -> "CONTEXT_SENDING_POLICY";
                case 57 -> context(input);
                case 58 -> protection(input);
                case 67 -> snackbar(input);
                default -> type + ":UNKNOWN";
            };
        } catch (final IOException | RuntimeException error) {
            // Diagnostics must not change playback or disclose the parser's raw error message.
            return type + ":INVALID_METADATA";
        }
    }

    private static String protection(final CodedInputStream input) throws IOException {
        Integer status = null;
        Integer maxRetries = null;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 8:
                    if (status != null) {
                        throw new IOException("Duplicate protection status");
                    }
                    status = input.readInt32();
                    break;
                case 16:
                    if (maxRetries != null) {
                        throw new IOException("Duplicate protection retry count");
                    }
                    maxRetries = input.readInt32();
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        return "STREAM_PROTECTION(status=" + (status == null ? "absent" : status)
                + " maxRetries=" + (maxRetries == null ? "absent" : maxRetries) + ")";
    }

    private static String playbackStart(final CodedInputStream input) throws IOException {
        int startTimeout = -1;
        int resumeTimeout = -1;
        String startPolicy = null;
        String resumePolicy = null;
        boolean videoIdPresent = false;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 10:
                    startPolicy = readahead(input.readByteArray());
                    break;
                case 18:
                    resumePolicy = readahead(input.readByteArray());
                    break;
                case 26:
                    videoIdPresent = true;
                    SabrWire.skip(input, tag);
                    break;
                case 32:
                    startTimeout = input.readInt32();
                    break;
                case 40:
                    resumeTimeout = input.readInt32();
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        return "PLAYBACK_START(startPolicyPresent=" + (startPolicy != null)
                + " resumePolicyPresent=" + (resumePolicy != null)
                + " videoIdPresent=" + videoIdPresent
                + " startTimeoutMs=" + startTimeout + " resumeTimeoutMs=" + resumeTimeout
                + (startPolicy == null ? "" : " start=" + startPolicy)
                + (resumePolicy == null ? "" : " resume=" + resumePolicy) + ")";
    }

    private static String readahead(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        int bandwidth = -1;
        int minimum = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                bandwidth = input.readInt32();
            } else if (tag == 16) {
                minimum = input.readInt32();
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return "(minMs=" + minimum + " minBytesPerSec=" + bandwidth + ")";
    }

    private static String cancellation(final CodedInputStream input) throws IOException {
        int interval = -1;
        int timeout = -1;
        int items = 0;
        int minimum = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                interval = input.readInt32();
            } else if (tag == 18) {
                items++;
                final int threshold = cancellationMinimum(input.readByteArray());
                if (threshold >= 0 && (minimum < 0 || threshold < minimum)) {
                    minimum = threshold;
                }
            } else if (tag == 24) {
                timeout = input.readInt32();
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return "CANCELLATION(intervalMs=" + interval + " items=" + items
                + " lowestMinMs=" + minimum + " noDataTimeoutMs=" + timeout + ")";
    }

    private static int cancellationMinimum(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        int minimum = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 24) {
                minimum = input.readInt32();
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return minimum;
    }

    private static boolean hasPayload(final CodedInputStream input) throws IOException {
        boolean present = false;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            present |= tag == 10;
            SabrWire.skip(input, tag);
        }
        return present;
    }

    private static String serverError(final CodedInputStream input) throws IOException {
        boolean typePresent = false;
        int code = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 16) {
                code = input.readInt32();
            } else {
                typePresent |= tag == 10;
                SabrWire.skip(input, tag);
            }
        }
        return "SERVER_ERROR(typePresent=" + typePresent + " code=" + code + ")";
    }

    private static String seek(final CodedInputStream input) throws IOException {
        long time = -1;
        int scale = -1;
        int source = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 8) {
                time = input.readInt64();
            } else if (tag == 16) {
                scale = input.readInt32();
            } else if (tag == 24) {
                source = input.readInt32();
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return "SEEK(ticks=" + time + " scale=" + scale + " source=" + source + ")";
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

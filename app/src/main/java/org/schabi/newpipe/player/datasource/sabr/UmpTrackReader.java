/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.function.Consumer;

/**
 * Streams one selected track from one UMP response. Only the small metadata
 * records are buffered. Media bytes are read directly into the caller's buffer.
 * Wire reference: https://github.com/LuanRT/googlevideo/tree/main/protos/video_streaming
 */
final class UmpTrackReader {
    private static final int MEDIA_HEADER = 20;
    private static final int MEDIA = 21;
    private static final int MEDIA_END = 22;
    private static final int NEXT_REQUEST_POLICY = 35;
    private static final int FORMAT_METADATA = 42;
    private static final int REDIRECT = 43;
    private static final int SERVER_ERROR = 44;
    private static final int SEEK = 45;
    private static final int RELOAD = 46;
    private static final int PLAYBACK_START_POLICY = 47;
    private static final int REQUEST_IDENTIFIER = 52;
    private static final int REQUEST_CANCELLATION_POLICY = 53;
    private static final int CONTEXT_UPDATE = 57;
    private static final int PROTECTION = 58;
    private static final int CONTEXT_SENDING_POLICY = 59;
    private static final int SNACKBAR = 67;
    private static final int MAX_PART = 16 * 1024 * 1024;
    private static final int MAX_METADATA = 64 * 1024;
    private static final int MAX_PARTS = 65536;
    private static final int LOG_PARTS = 16;
    private static final int LOG_HEADERS = 8;
    private static final int LOG_CONTROLS = 6;

    enum RedirectRejection {
        MALFORMED, DUPLICATE, UNKNOWN_PART, INCOMPLETE_TRACK, DESTINATION, EXPIRED, LOOP, LIMIT
    }

    enum Outcome {
        OPEN, COMPLETE, CONTROL_WAIT, CONTROL_ERROR, EMPTY, NO_SELECTED_HEADER,
        MISSING_END, TRUNCATED, INTERRUPTED_IO, IO_ERROR, PROTECTION_UNCONFIRMED,
        COMPLETE_PENDING, PROTECTION_PENDING_WAIT, PROTECTION_PENDING_NO_COMPLETE_MEDIA,
        ATTESTATION_REQUIRED, REDIRECT, REDIRECT_REJECTED, POLICY_WAIT
    }

    /** Clean response boundary reached without a complete selected segment. */
    static final class IncompleteTrackException extends EOFException {
        IncompleteTrackException() {
            super("Missing complete UMP track");
        }
    }

    static final class ControlException extends IOException {
        ControlException(final IOException cause) {
            super("Unsupported or exhausted SABR control response", cause);
        }
    }

    /** An explicit refusal or stalled pending response is terminal, not a network retry. */
    static final class ProtectionException extends IOException {
        final boolean attestationRequired;

        ProtectionException(final IOException cause) {
            this(cause, false);
        }

        ProtectionException(final IOException cause, final boolean attestationRequired) {
            super(attestationRequired ? "SABR attestation required"
                    : "SABR stream protection not confirmed", cause);
            this.attestationRequired = attestationRequired;
        }
    }

    private final DataInputStream input;
    private final SabrTrack track;
    private final SabrSession session;
    private final Consumer<SabrWire.ProtectionStatus> observer;
    private final boolean[] active = new boolean[256];
    private final byte[] scratch = new byte[4096];
    private int current = -1;
    private int remaining;
    private int parts;
    private long expected;
    private long received;
    private boolean completed;
    private boolean ended;
    private boolean unknownPart;
    private boolean controlsOnly = true;
    private boolean requestMetadata;
    private RedirectRejection redirectRejection;
    private String redirect;
    private boolean playbackStartPolicy;
    private boolean protectionPending;
    private int protectionParts;
    private Outcome outcome = Outcome.OPEN;
    private long declaredPayloadBytes;
    private long mediaBytes;
    private int selectedHeaders;
    private int selectedEnds;
    private int otherHeaders;
    private final StringBuilder partSample = new StringBuilder();
    private final StringBuilder headerSample = new StringBuilder();
    private int controlParts;
    private final StringBuilder controlSample = new StringBuilder();
    private String protection = "-";
    private String startThresholds;
    private String cancellationThresholds;

    UmpTrackReader(final InputStream source, final SabrTrack track) {
        this(source, track, null);
    }

    UmpTrackReader(final InputStream source, final SabrTrack track, final SabrSession session) {
        this(source, track, session, null);
    }

    UmpTrackReader(final InputStream source, final SabrTrack track, final SabrSession session,
                   final Consumer<SabrWire.ProtectionStatus> observer) {
        this.observer = observer;
        this.session = session;
        this.protectionPending = session != null && session.protectionPending();
        this.input = new DataInputStream(source);
        this.track = track;
    }

    int read(final byte[] target, final int offset, final int size) throws IOException {
        try {
            return readMedia(target, offset, size);
        } catch (final IOException error) {
            if (outcome == Outcome.OPEN) {
                if (error instanceof InterruptedIOException) {
                    outcome = Outcome.INTERRUPTED_IO;
                } else if (error instanceof EOFException) {
                    outcome = Outcome.TRUNCATED;
                } else {
                    outcome = Outcome.IO_ERROR;
                }
            }
            throw error;
        }
    }

    private int readMedia(final byte[] target, final int offset, final int size)
            throws IOException {
        if (size == 0) {
            return 0;
        }
        while (remaining == 0) {
            checkInterrupted();
            if (ended) {
                return -1;
            }
            nextPart();
        }
        checkInterrupted();
        final int count = input.read(target, offset, Math.min(remaining, size));
        if (count < 0) {
            throw new EOFException("Incomplete UMP media payload");
        }
        remaining -= count;
        received += count;
        mediaBytes += count;
        return count;
    }

    private void nextPart() throws IOException {
        final int first = input.read();
        if (first < 0) {
            // Commit a route only at a clean response boundary. A trailing refusal wins.
            if (redirect != null) {
                if (unknownPart) {
                    throw rejectRedirect(RedirectRejection.UNKNOWN_PART);
                }
                // A route changes the next request, not the contents of this response.
                // Require MEDIA_END even for interleaved tracks we did not select.
                if (hasOpenTrack()) {
                    throw rejectRedirect(RedirectRejection.INCOMPLETE_TRACK);
                }
                outcome = Outcome.REDIRECT;
                ended = true;
                return;
            }
            if (session != null && current == -1 && !completed
                    && selectedHeaders == 0 && otherHeaders == 0
                    && session.hasControlWait()) {
                try {
                    // A pending response may carry request identifiers and cancellation
                    // metadata alongside an explicit backoff (b69, paused audio). Neither
                    // metadata nor a pending status alone authorizes another request.
                    if (unknownPart
                            || (requestMetadata && (protectionParts != 1 || !protectionPending))
                            || (playbackStartPolicy && !protectionPending)) {
                        throw new IOException("Unknown part in SABR control response");
                    }
                    session.controlWait();
                } catch (final IOException error) {
                    throw controlError(error);
                }
                outcome = protectionPending ? Outcome.PROTECTION_PENDING_WAIT
                        : Outcome.CONTROL_WAIT;
                ended = true;
                return;
            }
            // A complete response may contain only other itags. Do not treat those
            // bytes as selected media or advance the committed buffered range.
            if (session != null && selectedHeaders == 0 && !unknownPart && !hasOpenTrack()
                    && protectionParts == 1 && protectionPending
                    && session.planPolicyWait(controlsOnly)) {
                outcome = Outcome.POLICY_WAIT;
                ended = true;
                return;
            }
            if (current != -1 || !completed) {
                if (protectionPending) {
                    // A pending response alone grants no permission to replay or renew.
                    outcome = Outcome.PROTECTION_PENDING_NO_COMPLETE_MEDIA;
                    throw new ProtectionException(
                            new IOException("SABR pending without a complete track or wait"));
                }
                if (parts == 0) {
                    outcome = Outcome.EMPTY;
                } else if (selectedHeaders == 0) {
                    outcome = Outcome.NO_SELECTED_HEADER;
                } else {
                    outcome = Outcome.MISSING_END;
                }
                throw new IncompleteTrackException();
            }
            outcome = protectionPending ? Outcome.COMPLETE_PENDING : Outcome.COMPLETE;
            ended = true;
            return;
        }
        parts++;
        if (parts > MAX_PARTS) {
            throw new IOException("Too many UMP parts");
        }
        final int type = number(first);
        final int length = number(input.readUnsignedByte());
        declaredPayloadBytes += length;
        if (parts <= LOG_PARTS) {
            appendSample(partSample, type + ":" + length);
        }
        if (length > MAX_PART) {
            throw new IOException("Excessive UMP part size");
        }
        controlsOnly &= type == PLAYBACK_START_POLICY || type == PROTECTION
                || type == REQUEST_IDENTIFIER || type == REQUEST_CANCELLATION_POLICY
                || type == NEXT_REQUEST_POLICY;
        handlePart(type, length);
    }

    private void handlePart(final int type, final int length) throws IOException {
        switch (type) {
            case MEDIA_HEADER:
                start(SabrWire.header(metadata(length)));
                break;
            case MEDIA:
                media(length);
                break;
            case MEDIA_END:
                finish(length);
                break;
            case NEXT_REQUEST_POLICY:
            case CONTEXT_UPDATE:
            case CONTEXT_SENDING_POLICY:
                if (session == null) {
                    readControl(type, length);
                    break;
                }
                final byte[] control = metadata(length);
                recordControl(type, control);
                try {
                    if (type == NEXT_REQUEST_POLICY) {
                        session.policy(control);
                    } else if (type == CONTEXT_UPDATE) {
                        session.contextUpdate(control);
                    } else {
                        session.contextSendingPolicy(control);
                    }
                } catch (final IOException error) {
                    throw controlError(error);
                }
                break;
            case PLAYBACK_START_POLICY:
                // Diagnostic only; this does not implement a new playback policy.
                playbackStartPolicy = true;
                readControl(type, length);
                break;
            case SNACKBAR:
                readControl(type, length);
                break;
            case FORMAT_METADATA:
                if (session != null) {
                    session.metadata(metadata(length));
                } else {
                    discard(length);
                }
                break;
            case REQUEST_IDENTIFIER:
            case REQUEST_CANCELLATION_POLICY:
                requestMetadata = true;
                readControl(type, length);
                break;
            case REDIRECT:
                if (redirect != null) {
                    throw rejectRedirect(RedirectRejection.DUPLICATE);
                }
                if (session == null || length > MAX_METADATA) {
                    throw rejectRedirect(RedirectRejection.MALFORMED);
                }
                final byte[] payload = metadata(length);
                try {
                    redirect = SabrWire.redirect(payload);
                } catch (final IOException invalid) {
                    throw rejectRedirect(RedirectRejection.MALFORMED);
                }
                break;
            case SERVER_ERROR:
            case SEEK:
            case RELOAD:
                readControl(type, length);
                throw new IOException("SABR session cannot continue");
            case PROTECTION:
                readProtection(length);
                break;
            default:
                unknownPart = true;
                discard(length);
                break;
        }
    }

    private boolean hasOpenTrack() {
        for (final boolean open : active) {
            if (open) {
                return true;
            }
        }
        return false;
    }

    String redirect() {
        return outcome == Outcome.REDIRECT ? redirect : null;
    }

    ControlException rejectRedirect(final RedirectRejection reason) {
        redirectRejection = reason;
        outcome = Outcome.REDIRECT_REJECTED;
        return new ControlException(new IOException("Invalid SABR redirect"));
    }

    private void readProtection(final int length) throws IOException {
        protectionParts++;
        protection = "58:INVALID_METADATA";
        final SabrWire.ProtectionStatus status;
        try {
            final byte[] payload = metadata(length);
            // Keep the summary independently of the bounded general control sample.
            protection = UmpControlDiagnostics.describe(PROTECTION, payload);
            status = SabrWire.protectionStatus(payload);
        } catch (final InterruptedIOException cancelled) {
            throw cancelled;
        } catch (final IOException error) {
            outcome = Outcome.PROTECTION_UNCONFIRMED;
            throw new ProtectionException(error);
        }
        // Replace the previous response's pending state even on a terminal transition.
        protectionPending = status == SabrWire.ProtectionStatus.PENDING;
        if (session != null) {
            session.protectionPending(protectionPending);
        }
        if (status == SabrWire.ProtectionStatus.REQUIRED) {
            outcome = Outcome.ATTESTATION_REQUIRED;
            // A retry count is not permission to retry without satisfying the challenge.
            throw new ProtectionException(null, true);
        }
        // Only explicit, decoded parts count. The loader records REQUIRED after
        // closing the shared admission gate, independently of this observer.
        if (observer != null) {
            observer.accept(status);
        }
    }

    private ControlException controlError(final IOException error) {
        outcome = Outcome.CONTROL_ERROR;
        return new ControlException(error);
    }

    private void start(final SabrWire.Header header) throws IOException {
        final int id = header.id;
        if (selectedHeaders + otherHeaders < LOG_HEADERS) {
            appendSample(headerSample, Integer.toString(header.itag));
        }
        if (header.itag == track.itag) {
            selectedHeaders++;
        } else {
            otherHeaders++;
        }
        if (id < 0 || id >= active.length || active[id]) {
            throw new IOException("Invalid or duplicate UMP header ID");
        }
        if (header.itag == track.itag) {
            if (!track.matches(header) || current != -1 || header.compressed) {
                throw new IOException("Incompatible UMP segment");
            }
            if (session != null) {
                session.start(header);
            }
            current = id;
            expected = header.length;
            received = 0;
        }
        active[id] = true;
    }

    private void media(final int length) throws IOException {
        if (length < 1) {
            throw new IOException("UMP media has no header ID");
        }
        final int id = input.readUnsignedByte();
        if (!active[id]) {
            throw new IOException("Unknown UMP header ID");
        }
        if (current != id) {
            discard(length - 1);
            return;
        }
        if (expected >= 0 && received + length - 1 > expected) {
            throw new IOException("UMP segment exceeds declared size");
        }
        remaining = length - 1;
    }

    private void finish(final int length) throws IOException {
        if (length != 1) {
            throw new IOException("Invalid UMP end marker");
        }
        final int id = input.readUnsignedByte();
        if (!active[id]) {
            throw new IOException("Unexpected UMP end marker");
        }
        active[id] = false;
        if (current == id) {
            if (received == 0 || (expected >= 0 && received != expected)) {
                throw new EOFException("Incomplete UMP segment");
            }
            if (session != null) {
                session.finish();
            }
            current = -1;
            completed = true;
            selectedEnds++;
        }
    }

    private static void appendSample(final StringBuilder sample, final String value) {
        if (sample.length() != 0) {
            sample.append(',');
        }
        sample.append(value);
    }

    private void readControl(final int type, final int length) throws IOException {
        if (controlParts >= LOG_CONTROLS) {
            controlParts++;
            discard(length);
        } else if (length > MAX_METADATA) {
            controlParts++;
            appendSample(controlSample, type + ":TOO_LARGE");
            discard(length);
        } else {
            recordControl(type, metadata(length));
        }
    }

    private void recordControl(final int type, final byte[] payload) {
        controlParts++;
        if (controlParts <= LOG_CONTROLS) {
            final String description = UmpControlDiagnostics.describe(type, payload);
            appendSample(controlSample, description);
            if (type == PLAYBACK_START_POLICY) {
                startThresholds = description;
            } else if (type == REQUEST_CANCELLATION_POLICY) {
                cancellationThresholds = description;
            }
        }
    }

    Outcome outcome() {
        return outcome;
    }

    SabrSession.CookieChange cookieChange() {
        return session == null ? SabrSession.CookieChange.NO_POLICY : session.cookieChange();
    }

    String startThresholds() {
        return startThresholds;
    }

    String cancellationThresholds() {
        return cancellationThresholds;
    }

    int finalSegment() {
        return session == null ? -1 : session.finalSegment();
    }

    long declaredEndMs() {
        return session == null ? -1 : session.declaredEndMs();
    }

    int targetMs() {
        return session == null ? 0 : session.targetMs();
    }

    SabrSession.PolicyDecision policyDecision() {
        return session == null ? SabrSession.PolicyDecision.NONE : session.policyDecision();
    }

    // Only numeric protocol metadata and fixed outcomes are exported. No body bytes or IDs.
    String diagnostics() {
        return "outcome=" + outcome + " parts=" + parts
                + " declaredPayloadBytes=" + declaredPayloadBytes
                + " mediaBytes=" + mediaBytes + " selectedHeaders=" + selectedHeaders
                + " selectedEnds=" + selectedEnds + " otherHeaders=" + otherHeaders
                + " partSample=" + sample(partSample, parts > LOG_PARTS)
                + " itagSample="
                + sample(headerSample, selectedHeaders + otherHeaders > LOG_HEADERS)
                + " controls=" + sample(controlSample, controlParts > LOG_CONTROLS)
                + " protection=" + protection + " protectionPending=" + protectionPending
                + (cookieChange() == SabrSession.CookieChange.NO_POLICY
                        ? "" : " cookieChange=" + cookieChange())
                + (policyDecision() == SabrSession.PolicyDecision.NONE
                        ? "" : " policyDecision=" + policyDecision())
                + (redirectRejection == null ? "" : " redirectReason=" + redirectRejection);
    }

    private static String sample(final StringBuilder values, final boolean omitted) {
        if (values.length() == 0) {
            return "-";
        }
        return values.toString() + (omitted ? ",..." : "");
    }

    private byte[] metadata(final int length) throws IOException {
        if (length > MAX_METADATA) {
            throw new IOException("Excessive UMP metadata");
        }
        final byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }

    private void discard(final int length) throws IOException {
        int left = length;
        while (left > 0) {
            checkInterrupted();
            final int size = Math.min(left, scratch.length);
            input.readFully(scratch, 0, size);
            left -= size;
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Interrupted UMP read");
        }
    }

    // UMP uses a leading-one prefix, unlike the protobuf payload inside a part.
    private int number(final int first) throws IOException {
        if (first < 128) {
            return first;
        }
        final int extra = Math.min(4, Integer.numberOfLeadingZeros((~first) << 24));
        final int lowBits = extra == 4 ? 0 : 7 - extra;
        long value = first & ((1 << lowBits) - 1);
        for (int i = 0; i < extra; i++) {
            value |= (long) input.readUnsignedByte() << (lowBits + 8 * i);
        }
        if (value > Integer.MAX_VALUE) {
            throw new IOException("UMP field out of range");
        }
        return (int) value;
    }
}

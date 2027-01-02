/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import com.google.protobuf.CodedInputStream;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongPredicate;

/**
 * One sequential VOD track from a requested time. Only MEDIA_END commits a segment.
 * Any failure aborts this instance. Never reuse its state for another open.
 */
final class SabrSession {
    enum CookieChange {
        NO_POLICY, ABSENT, EMPTY, FIRST, CHANGED, SAME, CLEARED, MULTIPLE
    }

    enum PolicyDecision {
        NONE, INVALID_POLICY, NO_PROGRESS, LOW_BUFFER, LIMIT,
        WAIT, CONTROL_ONLY_WAIT, LATE_AUDIO_WAIT
    }

    private static final int MAX_BACKOFF_MS = 30000;
    private static final int MAX_CONTROL_WAITS = 3;
    private static final int MAX_CONTEXTS = 8;
    private final Map<Integer, Context> contexts = new LinkedHashMap<>();
    private final SabrTrack track;
    private final LongPredicate claimLateAudioWait;
    private PolicyDecision policyDecision = PolicyDecision.NONE;
    private boolean followedControlWait;
    private int finalSegment = -1;
    private long declaredEndMs = -1;
    private int firstSegment;
    private long startMs;
    private int lastSegment;
    private boolean initialized;
    private final long requestedMs;
    private long endMs;
    private int targetMs;
    private int minReadaheadMs;
    private int maxIntervalMs;
    private byte[] cookie;
    private CookieChange cookieChange = CookieChange.NO_POLICY;
    private int delayMs;
    private int controlWaits;
    private int controlWaitMs;
    private boolean receivedSegment;
    private boolean policySeen;
    private boolean multiplePolicies;
    private long requestPositionMs = -1;
    private long resumeAtMs = -1;
    private boolean protectionPending;
    private long lastModified = -1;
    private SabrWire.Header pending;

    SabrSession(final SabrTrack track) {
        this(track, 0);
    }

    SabrSession(final SabrTrack track, final long positionMs) {
        this(track, positionMs, null);
    }

    SabrSession(final SabrTrack track, final long positionMs,
                final LongPredicate claimLateAudioWait) {
        this.claimLateAudioWait = claimLateAudioWait;
        this.track = track;
        requestedMs = positionMs;
        endMs = positionMs;
    }

    void metadata(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        final SabrWire.Header format = new SabrWire.Header();
        long last = -1;
        long duration = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 10:
                    format.videoId = input.readStringRequireUtf8();
                    break;
                case 18:
                    SabrWire.readFormat(format,
                            CodedInputStream.newInstance(input.readByteArray()));
                    break;
                case 24:
                    duration = input.readInt64();
                    break;
                case 32:
                    last = input.readInt64();
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        if (format.itag != track.itag) {
            return;
        }
        checkIdentity(format);
        if (last < 1 || last > Integer.MAX_VALUE
                || (finalSegment != -1 && last != finalSegment)) {
            throw new IOException("Invalid SABR final segment");
        }
        finalSegment = (int) last;
        // Diagnostic only. Only completed segments advance the buffered range.
        if (duration >= 0) {
            declaredEndMs = duration;
        }
    }

    int finalSegment() {
        return finalSegment;
    }

    long declaredEndMs() {
        return declaredEndMs;
    }

    void beginResponse() {
        beginResponse(-1);
    }

    void beginResponse(final long positionMs) {
        followedControlWait = policyDecision == PolicyDecision.CONTROL_ONLY_WAIT
                && resumeAtMs >= 0 && positionMs >= resumeAtMs;
        policyDecision = PolicyDecision.NONE;
        requestPositionMs = positionMs;
        resumeAtMs = -1;
        multiplePolicies = false;
        cookieChange = CookieChange.NO_POLICY;
        delayMs = 0;
        targetMs = 0;
        minReadaheadMs = 0;
        maxIntervalMs = 0;
        receivedSegment = false;
        policySeen = false;
    }

    void policy(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        int backoff = 0;
        byte[] nextCookie = null;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 8:
                case 16:
                    final int target = input.readInt32();
                    if (tag == (track.audio ? 8 : 16)) {
                        targetMs = Math.max(0, target);
                    }
                    break;
                case 24:
                    maxIntervalMs = Math.max(0, input.readInt32());
                    break;
                case 32:
                    backoff = input.readInt32();
                    if (backoff < 0 || backoff > MAX_BACKOFF_MS) {
                        throw new IOException("Unsupported SABR backoff");
                    }
                    break;
                case 40:
                case 48:
                    final int minimum = input.readInt32();
                    if (tag == (track.audio ? 40 : 48)) {
                        minReadaheadMs = Math.max(0, minimum);
                    }
                    break;
                case 58:
                    nextCookie = input.readByteArray();
                    break;
                case 66:
                    if (!track.videoId.equals(input.readStringRequireUtf8())) {
                        throw new IOException("Unrelated SABR policy");
                    }
                    break;
                case 72:
                    if (input.readBool()) {
                        throw new IOException("SABR session restart required");
                    }
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        delayMs = Math.max(delayMs, backoff);
        cookieChange = policySeen ? CookieChange.MULTIPLE : compareCookie(nextCookie);
        cookie = nextCookie;
        multiplePolicies |= policySeen;
        policySeen = true;
    }

    private CookieChange compareCookie(final byte[] next) {
        if (next != null && next.length == 0) {
            return CookieChange.EMPTY;
        }
        if (next == null) {
            return cookie == null || cookie.length == 0
                    ? CookieChange.ABSENT : CookieChange.CLEARED;
        }
        if (cookie == null || cookie.length == 0) {
            return CookieChange.FIRST;
        }
        return Arrays.equals(cookie, next) ? CookieChange.SAME : CookieChange.CHANGED;
    }

    CookieChange cookieChange() {
        return cookieChange;
    }

    boolean hasControlWait() {
        return policySeen && delayMs > 0;
    }

    void controlWait() throws IOException {
        if (controlWaits >= MAX_CONTROL_WAITS
                || delayMs > MAX_BACKOFF_MS - controlWaitMs) {
            throw new IOException("SABR control wait budget exceeded");
        }
        controlWaits++;
        controlWaitMs += delayMs;
    }

    boolean planPolicyWait() {
        return planPolicyWait(false);
    }

    // Only the ordinary first wait is available outside the one-shot audio experiment.
    boolean planPolicyWait(final boolean controlsOnly) {
        if (!policySeen || multiplePolicies || delayMs != 0 || cookie == null || cookie.length == 0
                || targetMs <= 0 || maxIntervalMs <= 0) {
            policyDecision = PolicyDecision.INVALID_POLICY;
            return false;
        }
        if (lastSegment == 0 || complete() || requestPositionMs <= requestedMs) {
            policyDecision = PolicyDecision.NO_PROGRESS;
            return false;
        }
        if (controlWaits != 0) {
            policyDecision = PolicyDecision.LIMIT;
            return controlsOnly && followedControlWait && controlWaits == 1
                    && track.audio && claimLateAudioWait != null && planLateAudioWait();
        }

        final long bufferedMs = endMs - requestPositionMs;
        final long reserve = Math.max(minReadaheadMs, Math.max(2000, targetMs / 3));
        final long limit = Math.min(10000, Math.max(2000, maxIntervalMs / 2));
        final long advance = Math.min(limit, bufferedMs - reserve);
        if (bufferedMs < Math.max(2000, targetMs / 2)
                || advance < Math.min(2000, bufferedMs / 4)) {
            policyDecision = PolicyDecision.LOW_BUFFER;
            return false;
        }
        resumeAtMs = requestPositionMs + advance;
        policyDecision = controlsOnly ? PolicyDecision.CONTROL_ONLY_WAIT : PolicyDecision.WAIT;
        controlWaits++;
        return true;
    }

    // b73: the first two control-only policies arrived with 14996 and 4974 ms left.
    // Wait for at least 2 s more real progress, leaving room for the next response.
    // The source can grant this once, even across a seek or a new loader.
    private boolean planLateAudioWait() {
        final long reserve = Math.max(2000L, minReadaheadMs + 250L);
        final long position = endMs - reserve;
        final long advance = position - requestPositionMs;
        if (advance < 2000 || advance > Math.min(5000, maxIntervalMs / 2)
                || endMs - requestPositionMs > targetMs / 2) {
            policyDecision = PolicyDecision.LOW_BUFFER;
            return false;
        }
        if (!claimLateAudioWait.test(position)) {
            return false;
        }
        resumeAtMs = position;
        policyDecision = PolicyDecision.LATE_AUDIO_WAIT;
        controlWaits++;
        return true;
    }

    PolicyDecision policyDecision() {
        return policyDecision;
    }

    long requestPositionMs() {
        return requestPositionMs;
    }

    long resumeAtMs() {
        return resumeAtMs;
    }

    boolean policyWaitReady(final long playerTimeMs) {
        return resumeAtMs < 0 || (playerTimeMs >= resumeAtMs
                && (policyDecision != PolicyDecision.LATE_AUDIO_WAIT
                || endMs - playerTimeMs >= Math.max(1000, minReadaheadMs)));
    }

    boolean protectionPending() {
        return protectionPending;
    }

    void protectionPending(final boolean value) {
        protectionPending = value;
    }

    boolean waitingForProgress() {
        return controlWaits != 0;
    }

    // Context values are opaque, server-issued bytes, scoped to this session only.
    static final class Context {
        final byte[] value;
        final boolean send;

        Context(final byte[] value, final boolean send) {
            this.value = value;
            this.send = send;
        }
    }

    Map<Integer, Context> contexts() {
        return contexts;
    }

    void contextUpdate(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        int type = 0;
        int scope = 0;
        int policy = 0;
        byte[] value = null;
        boolean send = false;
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
                    value = input.readByteArray();
                    break;
                case 32:
                    send = input.readBool();
                    break;
                case 40:
                    policy = input.readInt32();
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        if (type <= 0 || (scope != 1 && scope != 4) || value == null
                || value.length == 0 || (policy != 1 && policy != 2)) {
            throw new IOException("Unsupported SABR context update");
        }
        if (policy == 2 && contexts.containsKey(type)) {
            return;
        }
        if (!contexts.containsKey(type) && contexts.size() >= MAX_CONTEXTS) {
            throw new IOException("Too many SABR contexts");
        }
        final Context previous = contexts.get(type);
        contexts.put(type, new Context(value, send || previous != null && previous.send));
    }

    // Part 59 operates only on values already issued to this open. Validate the entire
    // policy before mutating any value. Both packed and unpacked int32 lists are legal.
    void contextSendingPolicy(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        final Map<Integer, Integer> actions = new LinkedHashMap<>();
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            final int action = tag >>> 3;
            if (action < 1 || action > 3 || ((tag & 7) != 0 && (tag & 7) != 2)) {
                throw new IOException("Unsupported SABR context policy");
            }
            if ((tag & 7) == 0) {
                addAction(actions, action, input.readInt32());
            } else {
                final CodedInputStream list = CodedInputStream.newInstance(input.readByteArray());
                while (!list.isAtEnd()) {
                    addAction(actions, action, list.readInt32());
                }
            }
        }
        if (actions.isEmpty()) {
            throw new IOException("Empty SABR context policy");
        }
        for (final var entry : actions.entrySet()) {
            final int type = entry.getKey();
            if (entry.getValue() == 3) {
                contexts.remove(type);
            } else {
                contexts.put(type, new Context(contexts.get(type).value, entry.getValue() == 1));
            }
        }
    }

    private void addAction(final Map<Integer, Integer> actions, final int action, final int type)
            throws IOException {
        if (!contexts.containsKey(type) || actions.put(type, action) != null) {
            throw new IOException("Unknown or repeated SABR context type");
        }
    }

    private void checkIdentity(final SabrWire.Header header) throws IOException {
        if (!track.matches(header) || (lastModified >= 0 && lastModified != header.lastModified)) {
            throw new IOException("SABR format changed");
        }
        lastModified = header.lastModified;
    }

    void start(final SabrWire.Header header) throws IOException {
        checkIdentity(header);
        if (finalSegment < 1 || header.partial || header.compressed || header.length <= 0) {
            throw new IOException("Missing SABR metadata or unsupported segment");
        }
        if (header.initialization) {
            if (initialized || header.number > 0) {
                throw new IOException("Unexpected SABR initialization");
            }
        } else {
            checkSegment(header);
        }
        pending = header;
    }

    private void checkSegment(final SabrWire.Header header) throws IOException {
        if (!initialized || header.number < 1 || header.number > finalSegment
                || header.startMs < 0 || header.durationMs <= 0
                || header.durationMs > Long.MAX_VALUE - header.startMs
                || header.startMs + header.durationMs <= endMs) {
            throw new IOException("Invalid SABR segment");
        }
        if (lastSegment == 0) {
            // A cold seek starts at the segment containing the requested time.
            if (header.startMs > endMs || (endMs == 0 && header.number != 1)) {
                throw new IOException("SABR response missed the requested position");
            }
        } else if (header.number != lastSegment + 1
                || Math.abs(header.startMs - endMs) > 1) {
            throw new IOException("Non-contiguous SABR segment");
        }
    }

    void finish() {
        if (pending.initialization) {
            initialized = true;
        } else {
            if (lastSegment == 0) {
                firstSegment = pending.number;
                startMs = pending.startMs;
            }
            receivedSegment = true;
            lastSegment = pending.number;
            endMs = pending.startMs + pending.durationMs;
        }
        pending = null;
        controlWaits = 0;
        controlWaitMs = 0;
    }

    int firstSegment() {
        return firstSegment;
    }

    long startMs() {
        return startMs;
    }

    void resetPolicy() {
        // Only confirmed segment boundaries survive a credential change.
        cookie = null;
        beginResponse();
        contexts.clear();
        protectionPending = false;
        controlWaits = 0;
        controlWaitMs = 0;
    }

    boolean complete() {
        return lastSegment == finalSegment;
    }

    boolean initialized() {
        return initialized;
    }

    int lastSegment() {
        return lastSegment;
    }

    long playerTimeMs(final long sampleMs) {
        // A new open (including a seek) takes precedence over a stale callback.
        if (lastSegment == 0 || sampleMs < startMs || sampleMs > endMs) {
            return requestedMs;
        }
        return sampleMs;
    }

    boolean receivedSegment() {
        return receivedSegment;
    }

    int targetMs() {
        return targetMs;
    }

    long readaheadWaitMs(final long sampleMs, final long elapsedMs) {
        return readaheadWaitMs(sampleMs, elapsedMs, 0);
    }

    long readaheadWaitMs(final long sampleMs, final long elapsedMs, final long pausedMs) {
        // Only active time consumes the local pacing cap. The server interval uses
        // wall time even during a user pause. Explicit backoff is handled separately.
        final long activeMs = Math.max(0, elapsedMs - pausedMs);
        final long budget = Math.min(maxIntervalMs - elapsedMs, MAX_BACKOFF_MS - activeMs);
        if (resumeAtMs >= 0) {
            return Math.max(0, Math.min(resumeAtMs - playerTimeMs(sampleMs), budget));
        }
        if (!receivedSegment || targetMs <= 0 || maxIntervalMs <= 0) {
            return 0;
        }
        final long excess = endMs - playerTimeMs(sampleMs) - targetMs;
        return Math.max(0, Math.min(excess, budget));
    }

    long endMs() {
        return endMs;
    }

    byte[] cookie() {
        return cookie;
    }

    int delayMs() {
        return delayMs;
    }
}

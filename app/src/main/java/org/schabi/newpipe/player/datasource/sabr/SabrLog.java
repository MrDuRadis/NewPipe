// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;
import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Bounded, per-source diagnostics. No free text, URLs, track objects or exceptions. */
public final class SabrLog {
    private static final int START_LIMIT = 40;
    private static final int TAIL_LIMIT = 76;
    private static final int BATCH_TAIL_LIMIT = 256;
    private static final byte[] SALT = UUID.randomUUID().toString()
            .getBytes(StandardCharsets.UTF_8);
    final String sessionKey = UUID.randomUUID().toString();
    private final String videoKey;
    private static volatile long generation;
    @Nullable private static volatile SabrLog current;

    public enum Event {
        BUFFERING, READY, ENDED, IDLE, FIRST_FRAME, PLAYER_ERROR, PLAYER_HTTP,
        OPEN, BAD_TYPE, OPEN_FAILED, READ_FAILED, FIRST_BYTES, RENEW,
        DIRECT_FALLBACK, DIRECT_RESOLVE, RECOVERY_UNAVAILABLE, RECOVERY_TOO_LATE,
        TRACK_BYTES, SESSION_DELAY_MS, ATTACHED, PLAY_REQUESTED, PAUSE_REQUESTED,
        PLAYING, NOT_PLAYING, ATTESTATION_BLOCKED, READAHEAD_WAIT_MS, POLICY_RESUME_AT_MS,
        POLICY_STALLED, PAUSE_WAIT_MS
    }

    /** Evidence from explicit UMP parts, independent of proof age or HTTP success. */
    public enum Protection {
        UNSEEN, PENDING, CONFIRMED, REQUIRED, INVALID
    }

    // Only clean selected media advances the confirmed ranges for this source.
    public record ProtectionReport(Protection audio, Protection video,
                                   long audioThroughMs, long videoThroughMs, int denied403) {
        public boolean required() {
            return audio == Protection.REQUIRED || video == Protection.REQUIRED;
        }

        public boolean confirmedThrough(final long targetMs) {
            return targetMs > 0 && denied403 == 0
                    && audio == Protection.CONFIRMED && video == Protection.CONFIRMED
                    && audioThroughMs >= targetMs && videoThroughMs >= targetMs;
        }
    }

    enum BodyType {
        UMP, HTML, JSON, TEXT, OTHER, UNKNOWN
    }

    enum Failure {
        CANCELLED, INTERRUPTED, TIMEOUT, DNS, TLS, CONNECT, NO_ROUTE, SOCKET, EOF,
        PROTOCOL, SERVICE, IO
    }

    private final ArrayDeque<String> startup = new ArrayDeque<>();
    // Retain a fixed-size summary even when the middle of the event log is evicted.
    private static final class TrackStats {
        private int itag;
        private int calls;
        private long firstPolicyMs = -1;
        private long lastRequestMs = -1;
        private long lastAheadMs = -1;
        private int lastHttp = -1;
        private int waits;
        private int httpErrors;
        private int callFailures;
        private int bodyFailures;
        private Failure lastBodyFailure;
        private long bytes;
        private long lastMediaEndMs = -1;
        private int lastMediaCall;
        private UmpTrackReader.Outcome lastOutcome;
        private SabrSession.PolicyDecision lastDecision = SabrSession.PolicyDecision.NONE;
        private int currentCall;
        private int requestSegment;
        private Protection protection = Protection.UNSEEN;
        private int pendingCall;
        private int confirmedCall;
        private int transitionCall;
        private long confirmedThroughMs = -1;
        private int proofMatches;
        private int verifiedWrites;
        private int firstProofGap;
        private SabrProofAudit.Path lastProofPath = SabrProofAudit.Path.UNOBSERVED;
        private final SessionStats state = new SessionStats();

        void audit(final SabrCallTrace trace, final int call) {
            state.request(trace.sessionAudit(), trace.fields(), call);
            lastProofPath = trace.path();
            if (lastProofPath == SabrProofAudit.Path.MATCH) {
                proofMatches++;
                if (trace.fullWrite()) {
                    verifiedWrites++;
                    return;
                }
            }
            if (firstProofGap == 0) {
                firstProofGap = call;
            }
        }

        void begin(final int call, final long number) {
            currentCall = call;
            // Another open or renewal cannot inherit confirmation from an old session.
            if (number == 0 && protection != Protection.REQUIRED) {
                state.newOpen();
                protection = Protection.UNSEEN;
                pendingCall = 0;
                confirmedCall = 0;
                transitionCall = 0;
                confirmedThroughMs = -1;
            }
        }

        void observe(final int call, final Protection next) {
            // A late response cannot confirm a newer loader. Refusal is source-wide.
            if (protection == Protection.REQUIRED || (call != currentCall
                    && next != Protection.REQUIRED)) {
                return;
            }
            if (next == Protection.PENDING && pendingCall == 0) {
                pendingCall = call;
            }
            if (next == Protection.CONFIRMED) {
                if (confirmedCall == 0) {
                    confirmedCall = call;
                }
                if (protection == Protection.PENDING && transitionCall == 0) {
                    transitionCall = call;
                }
            } else {
                confirmedThroughMs = -1;
            }
            protection = next;
        }

        void appendTo(final StringBuilder result, final boolean audio) {
            if (calls > 0) {
                result.append('\n').append(label(audio)).append("SUMMARY calls=").append(calls)
                        .append(" httpErrors=").append(httpErrors)
                        .append(" callFailures=").append(callFailures)
                        .append(" waits=").append(waits).append(" deliveredBytes=").append(bytes)
                        .append(" lastMediaEndMs=").append(lastMediaEndMs)
                        .append(" lastMediaCall=").append(lastMediaCall)
                        .append(" lastUmp=").append(lastOutcome == null ? "NONE" : lastOutcome)
                        .append(" itag=").append(itag).append(" lastHttp=").append(lastHttp)
                        .append(" policyAtMs=").append(firstPolicyMs)
                        .append(" requestMs=").append(lastRequestMs)
                        .append(" aheadMs=").append(lastAheadMs)
                        .append(" bodyFailures=").append(bodyFailures)
                        .append(" lastBodyFailure=").append(lastBodyFailure == null
                                ? "NONE" : lastBodyFailure)
                        .append(" protectionState=").append(protection)
                        .append(" firstPendingCall=").append(pendingCall)
                        .append(" firstConfirmedCall=").append(confirmedCall)
                        .append(" pendingToConfirmedCall=").append(transitionCall)
                        .append(" confirmedThroughMs=").append(confirmedThroughMs)
                        .append(" proofMatches=").append(proofMatches)
                        .append(" verifiedWrites=").append(verifiedWrites)
                        .append(" firstProofGapCall=").append(firstProofGap)
                        .append(" lastProofPath=").append(lastProofPath)
                        .append(" lastPolicyDecision=").append(lastDecision);
                state.appendTo(result);
            }
        }
    }

    private static final class SessionStats {
        private int fieldMatches;
        private int firstFieldGap;
        private SabrFieldAudit firstFieldIssue;
        private int cookieMatches;
        private int contextMatches;
        private int firstGap;
        private int timedCalls;
        private int firstTimedCall;
        private long lastElapsedMs = -1;
        private int clockCall;
        private int emptyCookieMatches;
        private int rateMatches;
        private int firstRateCall;
        private float lastAbrRate = -1;
        private String firstAfter60;
        private String firstPendingGap;
        private int firstTargetMs;
        private int lastTargetMs;
        private int gaps;
        private int sameAtGap;
        private int changedAtGap;
        private int declaredLastSegment = -1;
        private long declaredEndMs = -1;
        private String startThresholds;
        private String cancellationThresholds;

        void request(final SabrRequestAudit audit, final SabrFieldAudit fields, final int call) {
            if (fields == SabrFieldAudit.MATCH) {
                fieldMatches++;
            } else if (firstFieldGap == 0) {
                firstFieldIssue = fields;
                firstFieldGap = call;
            }
            if (audit.cookie() == SabrRequestAudit.Path.MATCH) {
                cookieMatches++;
            } else if (audit.cookie() == SabrRequestAudit.Path.EMPTY_MATCH) {
                emptyCookieMatches++;
            }
            if (audit.contexts() == SabrRequestAudit.Path.MATCH) {
                contextMatches++;
            }
            if (audit.clock() == SabrRequestAudit.Path.MATCH) {
                if (timedCalls == 0) {
                    firstTimedCall = call;
                }
                timedCalls++;
                lastElapsedMs = audit.elapsedMs();
                clockCall = call;
            }
            if (audit.rate() == SabrRequestAudit.Path.MATCH) {
                if (rateMatches == 0) {
                    firstRateCall = call;
                }
                rateMatches++;
                lastAbrRate = audit.playbackRate();
            }
            if (firstGap == 0 && !audit.consistent()) {
                firstGap = call;
            }
        }

        void newOpen() {
            clockCall = 0;
            firstAfter60 = null;
            firstPendingGap = null;
            declaredLastSegment = -1;
            declaredEndMs = -1;
            startThresholds = null;
            cancellationThresholds = null;
        }

        private String checkpoint(final UmpTrackReader reader, final TrackStats track) {
            return "(call=" + track.currentCall
                    + " elapsedMs=" + (clockCall == track.currentCall ? lastElapsedMs : -1)
                    + " posMs=" + track.lastRequestMs + " fromSegment=" + track.requestSegment
                    + " advanced=" + (track.currentCall == track.lastMediaCall)
                    + " endMs=" + track.lastMediaEndMs + " ump=" + reader.outcome()
                    + " protection=" + track.protection + " cookie=" + reader.cookieChange() + ")";
        }

        void response(final UmpTrackReader reader, final TrackStats track) {
            if (firstAfter60 == null && clockCall == track.currentCall && lastElapsedMs >= 60000) {
                firstAfter60 = checkpoint(reader, track);
            }
            declaredLastSegment = reader.finalSegment();
            declaredEndMs = reader.declaredEndMs();
            if (reader.startThresholds() != null) {
                startThresholds = reader.startThresholds();
            }
            if (reader.cancellationThresholds() != null) {
                cancellationThresholds = reader.cancellationThresholds();
            }
            if (reader.targetMs() > 0) {
                if (firstTargetMs == 0) {
                    firstTargetMs = reader.targetMs();
                }
                lastTargetMs = reader.targetMs();
            }
            final UmpTrackReader.Outcome outcome = reader.outcome();
            if (outcome == UmpTrackReader.Outcome.POLICY_WAIT
                    || outcome == UmpTrackReader.Outcome.PROTECTION_PENDING_NO_COMPLETE_MEDIA) {
                if (firstPendingGap == null && track.protection == Protection.PENDING) {
                    firstPendingGap = checkpoint(reader, track);
                }
                gaps++;
                if (reader.cookieChange() == SabrSession.CookieChange.SAME) {
                    sameAtGap++;
                } else if (reader.cookieChange() == SabrSession.CookieChange.CHANGED) {
                    changedAtGap++;
                }
            }
        }

        void appendTo(final StringBuilder out) {
            out.append(" timedCalls=").append(timedCalls)
                    .append(" firstTimedCall=").append(firstTimedCall)
                    .append(" lastAbrElapsedMs=").append(lastElapsedMs)
                    .append(" cookieMatches=").append(cookieMatches)
                    .append(" contextMatches=").append(contextMatches)
                    .append(" firstStateGapCall=").append(firstGap)
                    .append(" emptyCookieMatches=").append(emptyCookieMatches)
                    .append(" rateMatches=").append(rateMatches)
                    .append(" firstRateCall=").append(firstRateCall)
                    .append(" lastAbrRate=").append(lastAbrRate)
                    .append(" firstTargetMs=").append(firstTargetMs)
                    .append(" lastTargetMs=").append(lastTargetMs)
                    .append(" pendingGaps=").append(gaps)
                    .append(" sameCookieAtGap=").append(sameAtGap)
                    .append(" changedCookieAtGap=").append(changedAtGap)
                    .append(" fieldMatches=").append(fieldMatches)
                    .append(" firstFieldGapCall=").append(firstFieldGap)
                    .append(" firstFieldIssue=").append(firstFieldIssue == null
                            ? "NONE" : firstFieldIssue)
                    .append(" declaredLastSegment=").append(declaredLastSegment)
                    .append(" declaredEndMs=").append(declaredEndMs);
            if (firstAfter60 != null) {
                out.append(" firstAfter60=").append(firstAfter60);
            }
            if (firstPendingGap != null) {
                out.append(" firstPendingGap=").append(firstPendingGap);
            }
            if (startThresholds != null) {
                out.append(" lastStart=").append(startThresholds);
            }
            if (cancellationThresholds != null) {
                out.append(" lastCancellation=").append(cancellationThresholds);
            }
        }
    }

    private final TrackStats audioStats = new TrackStats();
    private final TrackStats videoStats = new TrackStats();
    private long firstFrameMs = -1;
    private long firstPlayingMs = -1;
    private long lastSampleMs = -1;
    private int bufferingAfterPlaying;
    private String firstRequirement;
    private String firstError;
    private int requests;
    private int denials;
    private boolean initiallyDirect;
    private final long created = System.nanoTime();
    private final long epoch = generation;
    private final ArrayDeque<String> events = new ArrayDeque<>();
    private final String extraction;
    private final boolean audioOnly;
    private int fallback;
    private boolean started;
    private int removed;
    @Nullable private SabrBatch.Options plan;
    private boolean expanded;
    private boolean passed30;
    private boolean passed90;
    private long lastPosition = -1;
    private long lastBuffer = -1;
    private int lastAudio = -1;
    private int lastVideo = -1;
    private int seeks;
    private int pauses;
    private long pauseStart = -1;
    private long pausedMs;
    private boolean ended;
    private long firstSpeedChangeMs = -1;
    private int changes;
    private float lastSpeed = -1;
    private String lastMarker;
    private String lastPause;
    private String terminalProof;
    private String initialProof;
    private long firstPosition = -1;
    private long firstPlayingPosition = -1;
    private int audioOpens;
    private long firstOpenMs = -1;
    private long lastOpenMs = -1;
    private long firstNonzeroOpenMs = -1;
    private long firstRequestMs = -1;
    private int initialCalls;
    private long openingDelayMs = -1;
    private long openingDelayAtMs = -1;
    private float measuredTrialSpeed = -1;
    private boolean resumedBeforePlaying;
    private boolean movedDuringTrial;
    private boolean audioAdvancedAtTarget;
    @Nullable private SabrBatch.AudioMode audioMode;
    private float trialSpeed = -1;
    private long lateTargetMs = -1;
    private int lateCall;
    private long latePositionMs = -1;
    private long lateMediaEndMs = -1;
    private UmpTrackReader.Outcome lateOutcome;
    private Protection lateProtection = Protection.UNSEEN;
    private long lastPlayingPosition = -1;

    public SabrLog(@Nullable final WebSabrSession.Status status, final boolean audioOnly) {
        this(status, audioOnly, null);
    }

    public SabrLog(@Nullable final WebSabrSession.Status status, final boolean audioOnly,
                   @Nullable final String videoId) {
        videoKey = pseudonym(videoId);
        this.audioOnly = audioOnly;
        extraction = status == null ? "UNKNOWN" : status.name();
    }

    // Comparable within this process only. Neither the salt nor the raw ID is exported.
    private static String pseudonym(@Nullable final String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            return "unknown";
        }
        try {
            final var digest = MessageDigest.getInstance("SHA-256");
            digest.update(SALT);
            final byte[] hash = digest.digest(videoId.getBytes(StandardCharsets.UTF_8));
            return Long.toHexString(ByteBuffer.wrap(hash).getLong());
        } catch (final NoSuchAlgorithmException unavailable) {
            return "unknown";
        }
    }

    public static synchronized void reset() {
        generation++;
        current = null;
        SabrBatch.reset();
        SabrProofAudit.reset();
    }

    public static synchronized void activate(@Nullable final SabrLog log) {
        if (log == null) {
            SabrBatch.activate(null);
        } else if (log.epoch == generation) {
            SabrBatch.activate(log);
            current = log;
        }
    }

    @Nullable
    public static SabrLog latest() {
        final SabrLog result = current;
        return result != null && result.enabled() ? result : null;
    }

    public boolean enabled() {
        return epoch == generation;
    }

    public synchronized void selected(final int fallbackResource) {
        initiallyDirect = fallbackResource != 0;
        fallback = fallbackResource;
    }

    public synchronized int fallback() {
        return fallback;
    }

    public synchronized boolean useDirectOnStartup(final int reason, final long positionMs) {
        return useDirectOnStartup(reason, positionMs, 403);
    }

    public synchronized boolean useDirectOnStartup(final int reason, final long positionMs,
                                                    final int responseCode) {
        if (!enabled() || started || fallback != 0) {
            return false;
        }
        fallback = reason;
        player(Event.DIRECT_FALLBACK, positionMs, responseCode);
        return true;
    }

    public synchronized void player(final Event event, final long positionMs, final int code) {
        if (event == Event.PAUSE_REQUESTED && pauseStart < 0) {
            pauses++;
            pauseStart = elapsed();
        } else if (event == Event.PLAY_REQUESTED || event == Event.PLAYING
                || event == Event.ENDED || event == Event.PLAYER_ERROR) {
            finishPause();
        }
        if (event == Event.ENDED) {
            ended = true;
        }
        if (event == Event.READY || event == Event.FIRST_FRAME) {
            started = true;
        }
        if (event == Event.FIRST_FRAME && firstFrameMs < 0) {
            firstFrameMs = elapsed();
        } else if (event == Event.PLAYING && firstPlayingMs < 0) {
            firstPlayingMs = elapsed();
            firstPlayingPosition = positionMs;
        } else if (event == Event.BUFFERING && firstPlayingMs >= 0) {
            bufferingAfterPlaying++;
        } else if (event == Event.PLAYER_ERROR && firstError == null) {
            firstError = "atMs=" + elapsed() + " posMs=" + positionMs + " code=" + code;
        }
        add("player " + event + " posMs=" + positionMs + " code=" + code);
    }

    private void finishPause() {
        pausedMs = totalPausedMs();
        pauseStart = -1;
    }

    synchronized long totalPausedMs() {
        return pausedMs + (pauseStart < 0 ? 0 : elapsed() - pauseStart);
    }

    synchronized boolean paused() {
        return pauseStart >= 0 && enabled();
    }

    boolean audioOnly() {
        return audioOnly;
    }

    synchronized boolean finished() {
        return ended || (firstError != null && fallback == 0);
    }

    synchronized void configure(@Nullable final SabrBatch.Options value) {
        plan = value;
        // The abbreviated verdict also belongs to the single log after player teardown.
        if (value != null && value.audioMode != null) {
            audioMode = value.audioMode;
            trialSpeed = value.speed.value;
        }
        if (value != null) {
            expanded = true;
            changes++;
            add("lab OPTIONS " + value + " posMs=" + lastPosition);
        }
    }

    @Nullable
    public synchronized SabrBatch.Options plan() {
        return enabled() ? plan : null;
    }

    public synchronized boolean isAudioTrial() {
        return audioMode != null;
    }

    @Nullable
    synchronized String audioTrialKey() {
        return audioMode == null ? null : videoKey;
    }

    private boolean invalidStart() {
        return resumedBeforePlaying || firstPlayingPosition > 1500
                || firstNonzeroOpenMs > 0 || firstRequestMs > 1500;
    }

    private boolean audioTrialActive() {
        return enabled() && SabrBatch.isAudioProbe(plan) && audioOnly && videoStats.calls == 0
                && !invalidStart() && audioOpens <= 1 && !movedDuringTrial && fallback == 0
                && !initiallyDirect && denials == 0 && !finished();
    }

    synchronized boolean audioClockActive() {
        // The first continuation may arrive before PLAYING.
        return audioTrialActive() && audioMode != SabrBatch.AudioMode.A_BASELINE;
    }

    synchronized SabrWire.Timing audioTiming(final long elapsedMs) {
        if (!audioClockActive()) {
            return SabrWire.Timing.OMIT;
        }
        // Never substitute the requested preset for an actual player sample.
        final boolean measured = audioMode == SabrBatch.AudioMode.C_RATE
                && lastSpeed > 0 && lastSpeed < Float.POSITIVE_INFINITY;
        return new SabrWire.Timing(elapsedMs, measured ? lastSpeed : -1);
    }

    synchronized boolean lateAudioActive() {
        return audioTrialActive() && firstPlayingPosition >= 0
                && audioStats.protection == Protection.PENDING;
    }

    // One claim per active source, not per segment or loader. No automatic rearming.
    synchronized boolean claimLateAudioWait(final long position) {
        if (lateTargetMs >= 0 || !lateAudioActive()
                || audioStats.lastOutcome != UmpTrackReader.Outcome.POLICY_WAIT) {
            return false;
        }
        lateTargetMs = position;
        return true;
    }

    synchronized void lateAudioRequest(final int call, final long position) {
        lateCall = call;
        latePositionMs = position;
        add("audio LATE_POLICY_REQUEST call=" + call + " posMs=" + position
                + " plannedMs=" + lateTargetMs);
    }

    public synchronized void mark(final long position) {
        lastMarker = "atMs=" + elapsed() + " posMs=" + position;
        add("lab MARK " + lastMarker);
    }

    public synchronized void speed(final float value, final long position) {
        if (!finished()) {
            measuredTrialSpeed = value;
        }
        if (lastSpeed != value) {
            if (!finished() && firstPlayingMs >= 0 && firstSpeedChangeMs < 0) {
                firstSpeedChangeMs = position;
            }
            lastSpeed = value;
            add("player SPEED speed=" + value + " posMs=" + position);
        }
    }

    // Never pause twice at the same threshold or on a seek far beyond the checkpoint.
    public synchronized boolean pauseDue(final long position) {
        if (!enabled() || fallback != 0 || plan == null
                || (audioOnly && !audioTrialActive())) {
            return false;
        }
        final boolean at30 = !passed30 && position >= 30000 && position < 33000 && plan.pause30;
        final boolean at90 = !passed90 && position >= 90000 && position < 93000 && plan.pause90;
        passed30 |= position >= 30000;
        passed90 |= position >= 90000;
        if (at30 || at90) {
            lastPause = "atMs=" + elapsed() + " posMs=" + position;
            add("lab PAUSE " + lastPause);
            return true;
        }
        return false;
    }

    // Called by the existing UI progress loop. No additional timer or network activity.
    public synchronized boolean sampleDue() {
        final int interval = plan != null && plan.dense ? 1000 : 5000;
        return enabled() && (lastSampleMs < 0 || elapsed() - lastSampleMs >= interval);
    }

    public synchronized void progress(final long position, final long bufferedMs,
                                      final boolean playing, final boolean loading,
                                      final float speed, final int audioOut, final int videoOut) {
        lastSampleMs = elapsed();
        if (firstPosition < 0) {
            firstPosition = position;
            resumedBeforePlaying = firstPlayingMs < 0 && position > 1500;
        }
        lastPosition = position;
        lastBuffer = bufferedMs;
        lastSpeed = speed;
        if (!finished()) {
            measuredTrialSpeed = speed;
        }
        if (playing) {
            if (SabrBatch.isAudioProbe(plan) && position >= 90000
                    && lastPlayingPosition >= 87000 && position > lastPlayingPosition
                    && lastAudio >= 0 && audioOut > lastAudio) {
                audioAdvancedAtTarget = true;
            }
            lastPlayingPosition = position;
            lastAudio = audioOut;
            lastVideo = videoOut;
        }
        add("player PROGRESS posMs=" + position + " bufferedMs=" + bufferedMs
                + " playing=" + playing + " loading=" + loading + " speed=" + speed
                + " audioOut=" + audioOut + " videoOut=" + videoOut);
    }

    public synchronized void seek(final long fromMs, final long toMs) {
        seeks++;
        movedDuringTrial |= fromMs != toMs;
        add("player SEEK fromMs=" + fromMs + " toMs=" + toMs);
    }

    synchronized void track(final boolean audio, final Event event, final long value,
                            final int lastCall) {
        // OPEN can precede activation. A restored position may never emit a player SEEK.
        if (audioOnly && audio && event == Event.OPEN) {
            if (audioOpens == 0) {
                firstOpenMs = value;
            }
            audioOpens++;
            lastOpenMs = value;
            if (value > 0 && firstNonzeroOpenMs < 0) {
                firstNonzeroOpenMs = value;
            }
        }
        if (audioOnly && audio && event == Event.SESSION_DELAY_MS && lastCall == 1) {
            openingDelayMs = value;
            openingDelayAtMs = elapsed();
        }
        add(label(audio) + event + " " + value
                + (lastCall == 0 ? "" : " lastCall=" + lastCall));
    }

    public void extraction(final WebSabrSession.Report report) {
        add("extractor WEB webMs=" + report.webMs() + " preparation=" + report.preparation()
                + " prepareMs=" + report.prepareMs());
    }

    public void snapshotPlayer(final long position, final int state, final long bufferedMs,
                               final boolean playWhenReady, final boolean playing,
                               final boolean loading) {
        add("player SNAPSHOT posMs=" + position + " code=" + state + " bufferedMs=" + bufferedMs
                + " playWhenReady=" + playWhenReady + " playing=" + playing
                + " loading=" + loading);
    }

    public void sources(final int audio, final int video, final int videoOnly) {
        add("resolver DIRECT_OPTIONS audio=" + audio + " muxed=" + video
                + " videoOnly=" + videoOnly);
    }

    private static String label(final boolean audio) {
        return audio ? "audio " : "video ";
    }

    private TrackStats stats(final boolean audio) {
        return audio ? audioStats : videoStats;
    }

    synchronized int request(final boolean audio, final long number, final int itag,
                              final long positionMs, final int segment,
                              final long playerTimeMs, final int targetMs,
                              @Nullable final PoTokenDiagnostics diagnostics,
                              @Nullable final SabrTrackBuffers.Snapshot peer) {
        requests++;
        if (requests == 1 && audioOnly) {
            firstRequestMs = playerTimeMs;
            initialProof = proof(diagnostics);
        }
        if (audio && number == 0) {
            initialCalls++;
        }
        final TrackStats summary = stats(audio);
        summary.begin(requests, number);
        summary.calls++;
        summary.itag = itag;
        summary.requestSegment = segment;
        summary.lastRequestMs = playerTimeMs;
        summary.lastAheadMs = positionMs - playerTimeMs;
        add(label(audio) + "REQUEST " + number + " itag=" + itag
                + " endMs=" + positionMs + " lastSegment=" + segment
                + " playerTimeMs=" + playerTimeMs + " targetMs=" + targetMs
                + (peer == null ? "" : " peerItag=" + peer.track.itag
                + " peerEndMs=" + peer.endMs + " peerLastSegment=" + peer.lastSegment)
                + " call=" + requests + " aheadMs=" + (positionMs - playerTimeMs)
                + proof(diagnostics));
        return requests;
    }

    synchronized void response(final boolean audio, final long number, final int code,
                               final long waitMs, final BodyType type, final long length,
                               final boolean http2, final SabrCallTrace trace, final int call) {
        stats(audio).audit(trace, call);
        stats(audio).lastHttp = code;
        if (code != 200) {
            stats(audio).httpErrors++;
        }
        if (code == 403) {
            denials++;
        }
        add(label(audio) + "HTTP " + code + " rn=" + number + " headersMs=" + waitMs
                + " type=" + type + " declaredBytes=" + length + " h2=" + http2
                + trace.connectionInfo() + " call=" + call + trace.proofInfo());
    }

    synchronized void protection(final boolean audio, final int call,
                                 final SabrWire.ProtectionStatus status) {
        final Protection observed = switch (status) {
            case PENDING -> Protection.PENDING;
            case CONFIRMED -> Protection.CONFIRMED;
            case REQUIRED -> Protection.REQUIRED;
        };
        stats(audio).observe(call, observed);
        if (audio && call > 0 && call == lateCall) {
            lateProtection = observed;
        }
    }

    public synchronized ProtectionReport protectionReport() {
        return new ProtectionReport(audioStats.protection, videoStats.protection,
                audioStats.confirmedThroughMs, videoStats.confirmedThroughMs, denials);
    }

    synchronized void attestationRequired(final boolean audio, final long number,
                                          final SabrSession session, final int call) {
        stats(audio).observe(call, Protection.REQUIRED);
        final String detail = label(audio) + "ATTESTATION_REQUIRED rn=" + number
                + " requestPositionMs=" + session.requestPositionMs()
                + " endMs=" + session.endMs() + " lastSegment=" + session.lastSegment()
                + " call=" + call;
        if (firstRequirement == null) {
            firstRequirement = "atMs=" + elapsed() + " " + detail;
        }
        add(detail);
    }

    synchronized void umpResponse(final boolean audio, final long number,
                                  final UmpTrackReader reader,
                                  @Nullable final PoTokenDiagnostics diagnostics,
                                  final int call, final long delivered, final long lifetimeMs) {
        final TrackStats summary = stats(audio);
        summary.bytes += delivered;
        summary.lastOutcome = reader.outcome();
        if (summary.currentCall == call) {
            summary.state.response(reader, summary);
        }
        if (reader.policyDecision() != SabrSession.PolicyDecision.NONE) {
            summary.lastDecision = reader.policyDecision();
        }
        if (audio && call > 0 && call == lateCall) {
            lateOutcome = reader.outcome();
            if (lateOutcome == UmpTrackReader.Outcome.ATTESTATION_REQUIRED) {
                lateProtection = Protection.REQUIRED;
            } else if (lateOutcome == UmpTrackReader.Outcome.PROTECTION_UNCONFIRMED) {
                lateProtection = Protection.INVALID;
            }
            if (summary.lastMediaCall == call) {
                lateMediaEndMs = summary.lastMediaEndMs;
            }
        }
        if (summary.firstPolicyMs < 0 && reader.outcome() == UmpTrackReader.Outcome.POLICY_WAIT) {
            summary.firstPolicyMs = summary.lastRequestMs;
        }
        if (reader.outcome() == UmpTrackReader.Outcome.ATTESTATION_REQUIRED) {
            terminalProof = proof(diagnostics);
        } else if (reader.outcome() == UmpTrackReader.Outcome.PROTECTION_UNCONFIRMED) {
            summary.observe(call, Protection.INVALID);
        }
        if (reader.outcome() == UmpTrackReader.Outcome.POLICY_WAIT
                || reader.outcome() == UmpTrackReader.Outcome.CONTROL_WAIT
                || reader.outcome() == UmpTrackReader.Outcome.PROTECTION_PENDING_WAIT) {
            summary.waits++;
        }
        add(label(audio) + "UMP_RESPONSE rn=" + number + " " + reader.diagnostics()
                + " call=" + call + " deliveredBytes=" + delivered
                + " lifetimeMs=" + lifetimeMs + proof(diagnostics));
    }

    // A partially read body may have supplied bytes. Only clean EOF publishes a range.
    synchronized void mediaEnd(final boolean audio, final int call, final SabrSession session) {
        final TrackStats summary = stats(audio);
        summary.lastMediaEndMs = session.endMs();
        summary.lastMediaCall = call;
        if (call == summary.currentCall && summary.protection == Protection.CONFIRMED) {
            summary.confirmedThroughMs = session.endMs();
        }
        add(label(audio) + "RANGE call=" + call + " endMs=" + session.endMs()
                + " lastSegment=" + session.lastSegment());
    }

    private static String proof(@Nullable final PoTokenDiagnostics diagnostics) {
        if (diagnostics == null) {
            return " proofOrigin=UNKNOWN webViewIntegrityConfig=NOT_MEASURED";
        }
        final var value = diagnostics.snapshot();
        return " proofOrigin=" + value.origin() + " proofAgeMs=" + value.ageMs()
                + " proofLocalRemainingMs=" + value.localRemainingMs()
                + " proofKind=WEB_STREAMING_URL"
                + " webViewIntegrityConfig=" + value.webViewIntegrityConfig();
    }

    synchronized void failed(final boolean audio, final long number, final long waitMs,
                             final Failure kind, final SabrCallTrace trace, final int call) {
        stats(audio).audit(trace, call);
        stats(audio).callFailures++;
        add(label(audio) + "CALL_FAILED rn=" + number + " waitMs=" + waitMs + " kind=" + kind
                + trace.failureInfo() + " call=" + call + trace.proofInfo());
    }

    synchronized void bodyFailed(final boolean audio, final int call, final Failure kind,
                                 final long delivered, final long lifetimeMs) {
        final TrackStats summary = stats(audio);
        summary.bodyFailures++;
        summary.lastBodyFailure = kind;
        add(label(audio) + "BODY_FAILED call=" + call + " kind=" + kind
                + " deliveredBytes=" + delivered + " lifetimeMs=" + lifetimeMs);
    }

    private synchronized void add(final String entry) {
        if (!enabled()) {
            return;
        }
        final String line = "+" + elapsed() + "ms " + entry;
        if (startup.size() < START_LIMIT) {
            startup.addLast(line);
            return;
        }
        if (events.size() == (expanded ? BATCH_TAIL_LIMIT : TAIL_LIMIT)) {
            events.removeFirst();
            removed++;
        }
        events.addLast(line);
    }

    private long elapsed() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - created);
    }

    public synchronized String snapshot() {
        return render(true, null);
    }

    synchronized String summary() {
        return render(false, null);
    }

    // The audio-only verdict never substitutes for the paired playback probe.
    private String audioVerdict(final boolean closed) {
        if (audioStats.protection == Protection.REQUIRED) {
            return "ATTESTATION_REQUIRED";
        }
        if (fallback != 0 || initiallyDirect) {
            return "DIRECT";
        }
        if (denials > 0) {
            return "HTTP_403";
        }
        if (movedDuringTrial || videoStats.calls > 0) {
            return "INVALID_START_OR_TRACKS";
        }
        if (invalidStart()) {
            return "INVALID_RESUME";
        }
        if (audioOpens > 1) {
            return "INVALID_REOPEN";
        }
        final boolean pending = audioStats.lastOutcome
                == UmpTrackReader.Outcome.PROTECTION_PENDING_NO_COMPLETE_MEDIA;
        if (firstPlayingMs < 0 && (pending || firstError != null || ended)) {
            return "NO_PLAYBACK";
        }
        if (pending) {
            return "PENDING_NO_MEDIA";
        }
        if (firstError != null || audioStats.protection == Protection.INVALID) {
            return "ERROR";
        }
        if (closed && firstPlayingMs < 0 && audioStats.calls == 1 && initialCalls == 1
                && audioStats.bytes == 0
                && audioStats.lastOutcome == UmpTrackReader.Outcome.CONTROL_WAIT) {
            return "CLOSED_BEFORE_CONTINUATION";
        }
        if (lastPlayingPosition < 90000 || firstPlayingPosition < 0
                || audioStats.lastMediaEndMs < 90000) {
            return "INCOMPLETE";
        }
        if (!audioAdvancedAtTarget) {
            return "OUTPUT_UNVERIFIED";
        }
        return audioStats.protection == Protection.CONFIRMED
                && audioStats.confirmedThroughMs >= 90000
                ? "AUDIO_CONFIRMED" : "PROTECTION_UNCONFIRMED";
    }

    synchronized String render(final boolean detailed,
                               @Nullable final SabrBatch.CloseReason close) {
        if (!enabled()) {
            return "";
        }
        final StringBuilder result = new StringBuilder("mode=")
                .append(audioOnly ? "audio" : "video").append(" extraction=").append(extraction)
                .append(" selected=").append(fallback == 0 ? "SABR" : "direct")
                .append(" initial=").append(initiallyDirect ? "direct" : "SABR")
                .append(" requests=").append(requests).append(" denied403=").append(denials)
                .append(" elapsedMs=").append(elapsed()).append(" dropped=").append(removed);
        result.append(" firstFrameMs=").append(firstFrameMs)
                .append(" firstPlayingMs=").append(firstPlayingMs)
                .append(" bufferingAfterPlaying=").append(bufferingAfterPlaying);
        if (close != null) {
            result.append(" closedBy=").append(close);
        }
        if (audioMode != null) {
            result.append("\naudioProbe targetMs=90000 result=")
                    .append(audioVerdict(close != null))
                    .append(" startMs=").append(firstPlayingPosition)
                    .append(" moved=").append(movedDuringTrial)
                    .append(" outputAdvanced=").append(audioAdvancedAtTarget)
                    .append(" videoCalls=").append(videoStats.calls)
                    .append(" lateTargetMs=").append(lateTargetMs)
                    .append(" lateCall=").append(lateCall)
                    .append(" latePositionMs=").append(latePositionMs)
                    .append(" lateUmp=").append(lateOutcome == null ? "NONE" : lateOutcome)
                    .append(" lateProtection=").append(lateProtection)
                    .append(" lateMediaEndMs=").append(lateMediaEndMs)
                    .append(" trial=").append(audioMode)
                    .append(" trialSpeed=").append(trialSpeed)
                    .append(" measuredSpeed=").append(measuredTrialSpeed)
                    .append(" speedChangedAtMs=").append(firstSpeedChangeMs);
            if (initialProof != null) {
                result.append(initialProof);
            }
            result.append("\naudioStart opens=").append(audioOpens)
                    .append(" firstOpenMs=").append(firstOpenMs)
                    .append(" lastOpenMs=").append(lastOpenMs)
                    .append(" firstNonzeroOpenMs=").append(firstNonzeroOpenMs)
                    .append(" firstRequestMs=").append(firstRequestMs)
                    .append(" firstPosMs=").append(firstPosition)
                    .append(" initialCalls=").append(initialCalls)
                    .append(" continuations=").append(audioStats.calls - initialCalls)
                    .append(" openingDelayMs=").append(openingDelayMs)
                    .append(" openingDelayAtMs=").append(openingDelayAtMs);
        }
        videoStats.appendTo(result, false);
        audioStats.appendTo(result, true);
        if (firstRequirement != null) {
            result.append("\nfirstRequirement ").append(firstRequirement);
        }
        if (firstError != null) {
            result.append("\nfirstPlayerError ").append(firstError);
        }
        if (plan != null) {
            result.append("\nlab ").append(plan).append(" settingsApplied=").append(changes)
                    .append(" videoKey=").append(videoKey).append(" sessionKey=").append(sessionKey)
                    .append(" firstPosMs=").append(firstPosition)
                    .append(" speed=").append(lastSpeed).append(" seeks=").append(seeks)
                    .append(" pauses=").append(pauses).append(" pausedMs=").append(totalPausedMs())
                    .append(" pauseActive=").append(paused())
                    .append(" speedChangePosMs=").append(firstSpeedChangeMs)
                    .append(" ended=").append(ended).append(" lastPosMs=").append(lastPosition)
                    .append(" bufferMs=").append(lastBuffer)
                    .append(" lastPlayingPosMs=").append(lastPlayingPosition)
                    .append(" audioOut=").append(lastAudio).append(" videoOut=").append(lastVideo);
            if (lastPause != null) {
                result.append("\nlastLabPause ").append(lastPause);
            }
            if (lastMarker != null) {
                result.append("\nlastMarker ").append(lastMarker);
            }
            if (terminalProof != null) {
                result.append("\nrequirement").append(terminalProof);
            }
        }
        if (!detailed) {
            return result.toString();
        }
        for (final String entry : startup) {
            result.append('\n').append(entry);
        }
        if (removed > 0) {
            result.append("\n... omitted=").append(removed);
        }
        for (final String entry : events) {
            result.append('\n').append(entry);
        }
        return result.toString();
    }
}

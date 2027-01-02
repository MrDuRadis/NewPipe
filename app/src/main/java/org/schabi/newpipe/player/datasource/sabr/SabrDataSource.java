/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSpec;

import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;
import org.schabi.newpipe.player.datasource.sabr.UmpTrackReader.RedirectRejection;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.ProtocolException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.UnknownServiceException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import javax.net.ssl.SSLException;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.EventListener;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

/**
 * WEB delivery for one on-demand track. Only the player adapter opens at a time offset.
 * Do not wrap this source in a byte-range cache.
 */
public final class SabrDataSource extends BaseDataSource {
    public static final String TRACK_URI = "sabr://track";
    private static final int WAIT_POLL_MS = 250;
    private static final String UMP = "application/vnd.yt-ump";
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .eventListenerFactory(call -> {
                final var trace = call.request().tag(SabrCallTrace.class);
                return trace == null ? EventListener.NONE : trace;
            })
            .callTimeout(30, TimeUnit.SECONDS)
            .build();

    private static final int MAX_REDIRECTS = 3;
    private final List<HttpUrl> redirects = new ArrayList<>();
    private long routeExpiry = -1;
    private final SabrTrack track;
    private final Call.Factory calls;
    @Nullable private OkHttpClient trackClient;
    private final HttpUrl endpoint;
    private Headers deliveryHeaders = new Headers.Builder().build();
    private final byte[] config;
    private final byte[] token;
    private final long durationMs;
    private final long expirySeconds;
    private final LongSupplier nowMs;
    @Nullable private final LongSupplier playhead;
    private long requestStartedNanos;
    private long sessionStartedNanos;
    private boolean soloAudio;
    @Nullable private final SabrRenewal renewal;
    private final SabrAttestationState attestation;
    private SabrDataSource active = this;
    private SabrSession session;
    @Nullable private final SabrTrackBuffers buffers;
    @Nullable private volatile SabrTrackBuffers.Open publication;
    private long requestNumber;
    private int logCall;
    @Nullable private SabrLog log;
    @Nullable private PoTokenDiagnostics proofDiagnostics;
    private boolean firstBytes;
    private boolean lateAudioResponse;
    private long responseBytes;
    private boolean responseReported;
    private volatile CountDownLatch cancelled;
    @Nullable private volatile Call pending;
    @Nullable private Response response;
    @Nullable private UmpTrackReader reader;
    @Nullable private Uri uri;

    public SabrDataSource(final String endpoint, final SabrTrack track,
                          final byte[] config, final byte[] token) throws IOException {
        this(endpoint, track, config, token, CLIENT);
    }

    SabrDataSource(final String endpoint, final SabrTrack track,
                   final byte[] config, final byte[] token,
                   final Call.Factory calls) throws IOException {
        this(endpoint, track, config, token, calls, System::currentTimeMillis);
    }

    SabrDataSource(final String endpoint, final SabrTrack track,
                   final byte[] config, final byte[] token,
                   final Call.Factory calls, final LongSupplier nowMs) throws IOException {
        super(true);
        this.nowMs = nowMs;
        this.durationMs = 0;
        playhead = null;
        buffers = null;
        renewal = null;
        attestation = new SabrAttestationState();
        this.calls = calls;
        this.track = track;
        this.endpoint = destination(endpoint);
        expirySeconds = expiry(this.endpoint);
        this.config = config.clone();
        this.token = token.clone();
    }

    private static HttpUrl destination(final String endpoint) throws IOException {
        final HttpUrl url = HttpUrl.parse(endpoint);
        if (url == null || !url.isHttps() || url.port() != 443
                || !url.host().endsWith(".googlevideo.com")
                || !url.encodedPath().equals("/videoplayback")
                || !url.username().isEmpty() || !url.password().isEmpty()
                || url.fragment() != null || url.queryParameterNames().contains("pot")) {
            throw new IOException("Invalid SABR destination");
        }
        return url;
    }

    private SabrDataSource(final SabrDataSource template, final long durationMs,
                           @Nullable final SabrRenewal renewal,
                           final SabrAttestationState attestation,
                           @Nullable final LongSupplier playhead,
                           @Nullable final SabrTrackBuffers buffers) {
        super(true);
        this.buffers = buffers;
        this.playhead = playhead;
        this.durationMs = durationMs;
        this.renewal = renewal;
        this.attestation = attestation;
        log = template.log;
        proofDiagnostics = template.proofDiagnostics;
        calls = template.calls;
        track = template.track;
        endpoint = template.endpoint;
        deliveryHeaders = template.deliveryHeaders;
        expirySeconds = template.expirySeconds;
        nowMs = template.nowMs;
        config = template.config;
        token = template.token;
    }

    // Only the extractor can supply the WEB delivery pair. Never copy caller headers
    // or retain a reference to the manifest map in a playback loader.
    void attachDeliveryHeaders(final Map<String, List<String>> headers) {
        deliveryHeaders = SabrDeliveryHeaders.select(headers);
    }

    void attachLog(@Nullable final SabrLog itemLog) {
        log = itemLog;
    }

    // Assigned by the extractor adapter before the source is published to the player.
    void attachProofDiagnostics(@Nullable final PoTokenDiagnostics diagnostics) {
        proofDiagnostics = diagnostics;
    }

    private void record(final SabrLog.Event event, final long value) {
        if (log != null) {
            log.track(track.audio, event, value, logCall);
        }
    }

    SabrDataSource forPlayback(final long lengthMs) {
        return forPlayback(lengthMs, null);
    }

    SabrDataSource forPlayback(final long lengthMs, @Nullable final SabrRenewal refresh) {
        return forPlayback(lengthMs, refresh, attestation);
    }

    SabrDataSource forPlayback(final long lengthMs, @Nullable final SabrRenewal refresh,
                               final SabrAttestationState state) {
        return forPlayback(lengthMs, refresh, state, playhead);
    }

    SabrDataSource forPlayback(final long lengthMs, @Nullable final SabrRenewal refresh,
                               final SabrAttestationState state,
                               @Nullable final LongSupplier position) {
        return forPlayback(lengthMs, refresh, state, position, null);
    }

    SabrDataSource forPlayback(final long lengthMs, @Nullable final SabrRenewal refresh,
                               final SabrAttestationState state,
                               @Nullable final LongSupplier position,
                               @Nullable final SabrTrackBuffers paired) {
        if (lengthMs < 1 || lengthMs > Long.MAX_VALUE / 1000) {
            throw new IllegalArgumentException("Expected a finite SABR duration");
        }
        return new SabrDataSource(this, lengthMs, refresh, state, position, paired);
    }

    boolean isAudio() {
        return track.audio;
    }

    SabrTrackBuffers pairedBuffers(final SabrDataSource video) {
        if (!pairsWith(video)) {
            throw new IllegalArgumentException("Expected matching SABR audio and video");
        }
        return new SabrTrackBuffers(track, video.track);
    }

    boolean pairsWith(final SabrDataSource video) {
        return track.audio && !video.track.audio && track.videoId.equals(video.track.videoId)
                && track.clientId == video.track.clientId
                && track.clientVersion.equals(video.track.clientVersion)
                && deliveryHeaders.equals(video.deliveryHeaders)
                && endpoint.equals(video.endpoint) && Arrays.equals(config, video.config)
                && Arrays.equals(token, video.token);
    }

    boolean replaces(final SabrDataSource old) {
        return expirySeconds > old.expirySeconds && !expired()
                && track.lastModified > 0 && track.lastModified == old.track.lastModified
                && track.itag == old.track.itag && track.xtags.equals(old.track.xtags)
                && track.audio == old.track.audio && track.videoId.equals(old.track.videoId)
                && track.clientId == old.track.clientId
                && track.clientVersion.equals(old.track.clientVersion);
    }

    private boolean expired() {
        return expirySeconds >= 0 && nowMs.getAsLong() / 1000L >= expirySeconds;
    }

    private boolean accepts(final DataSpec spec) {
        if (durationMs == 0) {
            return spec.position == 0 && spec.httpRequestHeaders.isEmpty();
        }
        // ProgressiveMediaPeriod adds this optional ICY header. Never forward it.
        return spec.position < durationMs && (spec.httpRequestHeaders.isEmpty()
                || (spec.httpRequestHeaders.size() == 1
                && "1".equals(spec.httpRequestHeaders.get("Icy-MetaData"))));
    }

    /** A terminal response failure; only an initial response may switch source. */
    public abstract static class ResponseFailure extends IOException {
        @Nullable private final transient SabrLog opening;
        private final int responseCode;

        ResponseFailure(final String message, @Nullable final SabrLog opening,
                        final int responseCode, @Nullable final Throwable cause) {
            super(message, cause);
            this.opening = opening;
            this.responseCode = responseCode;
        }

        public boolean isOpeningOf(@Nullable final SabrLog candidate) {
            return opening != null && opening == candidate;
        }

        public boolean alreadyRecovered() {
            return opening != null && opening.fallback() != 0;
        }

        public int responseCode() {
            return responseCode;
        }

        @Nullable
        public static ResponseFailure find(final Throwable error) {
            Throwable cause = error;
            for (int depth = 0; cause != null && depth < 8; depth++) {
                if (cause instanceof ResponseFailure failure) {
                    return failure;
                }
                cause = cause.getCause();
            }
            return null;
        }
    }

    /** A denied POST is never retried. */
    public static final class ForbiddenException extends ResponseFailure {
        public ForbiddenException(@Nullable final SabrLog opening) {
            super("SABR HTTP 403", opening, 403, null);
        }

        @Nullable
        public static ForbiddenException find(final Throwable error) {
            return ResponseFailure.find(error) instanceof ForbiddenException denied
                    ? denied : null;
        }
    }

    /** An accepted HTTP response ended without a complete selected track. */
    public static final class IncompleteTrackException extends ResponseFailure {
        public IncompleteTrackException(@Nullable final SabrLog opening) {
            this(opening, null);
        }

        IncompleteTrackException(@Nullable final SabrLog opening,
                                 @Nullable final Throwable cause) {
            super("Missing complete UMP track", opening, 200, cause);
        }
    }

    /** Stop rather than reset or replay an unsupported server control response. */
    public static final class ControlFailure extends ResponseFailure {
        ControlFailure(final Throwable cause) {
            super("SABR control response cannot continue", null, 200, cause);
        }
    }

    /** A refused or stalled protection response must not trigger automatic recovery. */
    public static final class ProtectionFailure extends ResponseFailure {
        private final boolean attestationRequired;
        private final boolean pendingWithoutMedia;

        ProtectionFailure(final Throwable cause) {
            this(cause, false);
        }

        ProtectionFailure(final Throwable cause, final boolean attestationRequired) {
            this(cause, attestationRequired, false);
        }

        ProtectionFailure(final Throwable cause, final boolean attestationRequired,
                          final boolean pendingWithoutMedia) {
            super(attestationRequired ? "SABR attestation required"
                    : "SABR stream protection not confirmed", null, 200, cause);
            this.attestationRequired = attestationRequired;
            this.pendingWithoutMedia = pendingWithoutMedia;
        }

        public boolean isAttestationRequired() {
            return attestationRequired;
        }

        public boolean isPendingWithoutMedia() {
            return pendingWithoutMedia;
        }
    }

    /** A local expiry is distinct from a denial returned by the server. */
    public static final class ExpiredSessionException extends IOException {
        ExpiredSessionException() {
            super("Expired SABR session");
        }
    }

    private static long expiry(final HttpUrl url) throws IOException {
        if (!url.queryParameterNames().contains("expire")) {
            return -1;
        }
        final String value = url.queryParameter("expire");
        if (url.queryParameterValues("expire").size() == 1
                && value != null && value.matches("[0-9]{1,19}")) {
            try {
                return Long.parseLong(value);
            } catch (final NumberFormatException ignored) {
                // Keep untrusted URL values out of the error and its cause.
            }
        }
        throw new IOException("Invalid SABR expiry");
    }

    private void checkAttestation() throws ProtectionFailure {
        if (attestation.requiresAttestation()) {
            record(SabrLog.Event.ATTESTATION_BLOCKED, requestNumber);
            throw new ProtectionFailure(new IOException("SABR source requires attestation"), true);
        }
    }

    private static HttpUrl withoutRequestNumber(final HttpUrl url) {
        return url.newBuilder().removeAllQueryParameters("rn").build();
    }

    // Only the server's UMP control can move this track. HTTP redirects stay disabled.
    private void acceptRedirect(final String target) throws IOException {
        if (redirects.size() >= MAX_REDIRECTS) {
            throw reader.rejectRedirect(RedirectRejection.LIMIT);
        }
        final HttpUrl next;
        try {
            next = withoutRequestNumber(destination(target));
            routeExpiry = expiry(next);
        } catch (final IOException invalid) {
            throw reader.rejectRedirect(RedirectRejection.DESTINATION);
        }
        if (next.equals(withoutRequestNumber(active.endpoint)) || redirects.contains(next)) {
            throw reader.rejectRedirect(RedirectRejection.LOOP);
        }
        if (routeExpired()) {
            throw reader.rejectRedirect(RedirectRejection.EXPIRED);
        }
        redirects.add(next);
    }

    private boolean routeExpired() {
        return routeExpiry >= 0 && active.nowMs.getAsLong() / 1000L >= routeExpiry;
    }

    private void resetRoute() {
        redirects.clear();
        routeExpiry = -1;
    }

    // Never start a new playback or seek on a socket left idle by another open.
    // Keep connection reuse for sequential requests within this track only.
    Call.Factory callsForOpen() {
        if (active.calls != CLIENT) {
            return active.calls;
        }
        if (trackClient == null) {
            trackClient = CLIENT.newBuilder()
                    .connectionPool(new ConnectionPool(1, 30, TimeUnit.SECONDS))
                    .build();
        }
        return trackClient;
    }

    private void exchange() throws IOException {
        // Recheck after each server backoff and each seek, before creating the HTTP call.
        checkCancelled();
        checkAttestation();
        if (routeExpired()) {
            throw new ControlFailure(new ExpiredSessionException());
        }
        if (active.expired()) {
            if (session.protectionPending()) {
                throw new ProtectionFailure(new ExpiredSessionException());
            }
            if (session.waitingForProgress()) {
                throw new ControlFailure(new ExpiredSessionException());
            }
            if (renewal == null || active != this || track.lastModified <= 0) {
                throw new ExpiredSessionException();
            }
            checkAttestation();
            record(SabrLog.Event.RENEW, requestNumber);
            final SabrDataSource fresh = renewal.replacement(track.audio);
            checkCancelled();
            checkAttestation();
            if (!fresh.replaces(this)) {
                throw new ExpiredSessionException();
            }
            resetRoute();
            session.resetPolicy();
            requestNumber = 0;
            active = fresh;
        }
        final HttpUrl route = redirects.isEmpty() ? active.endpoint
                : redirects.get(redirects.size() - 1);
        final HttpUrl url = route.newBuilder()
                .setQueryParameter("rn", Long.toString(requestNumber))
                .build();
        final long playerTimeMs = session.playerTimeMs(
                playhead == null ? -1 : playhead.getAsLong());
        final boolean lateAudio = session.policyDecision()
                == SabrSession.PolicyDecision.LATE_AUDIO_WAIT;
        if (!session.policyWaitReady(playerTimeMs)
                || (lateAudio && (log == null || !log.lateAudioActive()))) {
            record(SabrLog.Event.POLICY_STALLED, playerTimeMs);
            throw new ProtectionFailure(new IOException("No SABR playback progress"));
        }
        final var peer = publication == null ? null : publication.peer(playerTimeMs);
        final SabrCallTrace trace = new SabrCallTrace();
        // Keep rn=0 identical in all trials. Activation may follow the opening POST.
        if (requestNumber == 0) {
            sessionStartedNanos = System.nanoTime();
        }
        final SabrWire.Timing timing = requestNumber > 0 && soloAudio && log != null
                ? log.audioTiming(elapsedMs(sessionStartedNanos)) : SabrWire.Timing.OMIT;
        final byte[] body = SabrWire.request(track, active.config, active.token,
                session, playerTimeMs, peer, timing);
        if (log != null && log.enabled()) {
            trace.inspect(SabrProofAudit.inspect(active.proofDiagnostics, active.token, body),
                    body.length);
            trace.inspectSession(SabrRequestAudit.inspect(session, body, timing),
                    SabrFieldAudit.inspect(body, track, active.config, session,
                            playerTimeMs, peer));
        }
        final Request request = new Request.Builder()
                .tag(SabrCallTrace.class, trace)
                .url(url)
                .headers(active.deliveryHeaders)
                .header("Accept", UMP)
                .header("Accept-Encoding", "identity")
                .post(new SessionBody(body))
                .build();
        checkAttestation();
        final Call call = callsForOpen().newCall(request);
        pending = call;
        checkCancelled();
        // Admission is checked again after a potentially concurrent refusal. Calls already
        // admitted may finish; no shared lock is held during network I/O.
        checkAttestation();
        responseBytes = 0;
        responseReported = false;
        requestStartedNanos = System.nanoTime();
        response = execute(call, playerTimeMs, trace, peer);
        checkCancelled();
        if (response.code() == 403) {
            // A sibling may have received a refusal while this HTTP request was in flight.
            checkAttestation();
            // Never retry or renew here. Only an initial open may offer a different source.
            throw new ForbiddenException(requestNumber == 0 && active == this ? log : null);
        }
        if (response.code() != 200) {
            throw new IOException("SABR HTTP " + response.code());
        }
        final MediaType type = response.body().contentType();
        if (type == null || !UMP.equalsIgnoreCase(type.type() + "/" + type.subtype())) {
            record(SabrLog.Event.BAD_TYPE, requestNumber);
            throw new IOException("Unexpected SABR response type");
        }
        lateAudioResponse = lateAudio;
        session.beginResponse(playhead == null ? -1 : playerTimeMs);
        final SabrLog report = log;
        final int callId = logCall;
        reader = new UmpTrackReader(response.body().byteStream(), track, session,
                report == null ? null : status -> report.protection(track.audio, callId, status));
        requestNumber++;
    }

    private Response execute(final Call call, final long playerTimeMs,
                             final SabrCallTrace trace,
                             @Nullable final SabrTrackBuffers.Snapshot peer) throws IOException {
        if (log == null || !log.enabled()) {
            return call.execute();
        }
        logCall = log.request(track.audio, requestNumber, track.itag, session.endMs(),
                session.lastSegment(), playerTimeMs, session.targetMs(),
                active.proofDiagnostics, peer);
        if (session.policyDecision() == SabrSession.PolicyDecision.LATE_AUDIO_WAIT) {
            log.lateAudioRequest(logCall, playerTimeMs);
        }
        final long start = requestStartedNanos;
        final Response result;
        try {
            result = call.execute();
        } catch (final IOException error) {
            log.failed(track.audio, requestNumber, elapsedMs(start), failure(call, error),
                    trace, logCall);
            throw error;
        }
        // Never consume an error body. Retain fixed categories and numeric metadata only.
        final var body = result.body();
        log.response(track.audio, requestNumber, result.code(), elapsedMs(start),
                body == null ? SabrLog.BodyType.UNKNOWN : bodyType(body.contentType()),
                body == null ? -1 : body.contentLength(), result.protocol() == Protocol.HTTP_2,
                trace, logCall);
        return result;
    }

    private static long elapsedMs(final long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private SabrLog.Failure failure(final Call call, final IOException error) {
        if (cancelled.getCount() == 0) {
            return SabrLog.Failure.CANCELLED;
        }
        if (Thread.currentThread().isInterrupted()) {
            return SabrLog.Failure.INTERRUPTED;
        }
        // OkHttp also cancels a call on deadline. Look for an explicit timeout
        // before interpreting isCanceled(). Never record the exception text.
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 8; depth++) {
            if (cause instanceof SocketTimeoutException
                    || (cause instanceof InterruptedIOException
                    && "timeout".equalsIgnoreCase(cause.getMessage()))) {
                return SabrLog.Failure.TIMEOUT;
            }
            cause = cause.getCause();
        }
        if (call.isCanceled()) {
            return SabrLog.Failure.CANCELLED;
        }
        cause = error;
        for (int depth = 0; cause != null && depth < 8; depth++) {
            if (cause instanceof InterruptedIOException) {
                return SabrLog.Failure.INTERRUPTED;
            } else if (cause instanceof UnknownHostException) {
                return SabrLog.Failure.DNS;
            } else if (cause instanceof SSLException) {
                return SabrLog.Failure.TLS;
            } else if (cause instanceof NoRouteToHostException) {
                return SabrLog.Failure.NO_ROUTE;
            } else if (cause instanceof ConnectException) {
                return SabrLog.Failure.CONNECT;
            } else if (cause instanceof SocketException) {
                return SabrLog.Failure.SOCKET;
            } else if (cause instanceof EOFException) {
                return SabrLog.Failure.EOF;
            } else if (cause instanceof ProtocolException) {
                return SabrLog.Failure.PROTOCOL;
            } else if (cause instanceof UnknownServiceException) {
                return SabrLog.Failure.SERVICE;
            }
            cause = cause.getCause();
        }
        return SabrLog.Failure.IO;
    }

    private static SabrLog.BodyType bodyType(@Nullable final MediaType type) {
        if (type == null) {
            return SabrLog.BodyType.UNKNOWN;
        }
        if (UMP.equalsIgnoreCase(type.type() + "/" + type.subtype())) {
            return SabrLog.BodyType.UMP;
        }
        if ("html".equalsIgnoreCase(type.subtype())) {
            return SabrLog.BodyType.HTML;
        }
        if ("json".equalsIgnoreCase(type.subtype())) {
            return SabrLog.BodyType.JSON;
        }
        return "text".equalsIgnoreCase(type.type())
                ? SabrLog.BodyType.TEXT : SabrLog.BodyType.OTHER;
    }

    private boolean isCancelled() {
        return cancelled.getCount() == 0 || Thread.currentThread().isInterrupted();
    }

    // An OkHttp socket timeout also extends InterruptedIOException. Only an actual
    // loader cancellation or thread interruption should take the cancellation path.
    private IOException playbackFailure(final IOException error) {
        if (isCancelled() || error instanceof ResponseFailure) {
            return error;
        }
        // An admitted sibling may fail after the other track received status 3.
        // Preserve the terminal decision through ExoPlayer's generic I/O handling.
        if (attestation.requiresAttestation()) {
            return new ProtectionFailure(error, true);
        }
        if (session != null && session.protectionPending()) {
            return new ProtectionFailure(error);
        }
        return error;
    }

    private void checkCancelled() throws InterruptedIOException {
        if (isCancelled()) {
            throw new InterruptedIOException("SABR request cancelled");
        }
    }

    private void nextResponse() throws IOException {
        // An empty lab response cannot start a chain of redirects or backoffs.
        if (lateAudioResponse && !session.receivedSegment()) {
            closeResponse();
            throw new ControlFailure(new IOException("No media after late audio request"));
        }
        final String target = reader.redirect();
        if (target != null) {
            acceptRedirect(target);
        }
        closeResponse();
        checkAttestation();
        if (session.resumeAtMs() >= 0) {
            record(SabrLog.Event.POLICY_RESUME_AT_MS, session.resumeAtMs());
        }
        if (session.delayMs() > 0) {
            record(SabrLog.Event.SESSION_DELAY_MS, session.delayMs());
        }
        try {
            // A sibling can receive status 3 during a server-directed delay.
            // End the wait on refusal or cancellation, never send a request early.
            long remainingMs = session.delayMs();
            final long delayStart = System.nanoTime();
            while (remainingMs > 0) {
                cancelled.await(Math.min(remainingMs, WAIT_POLL_MS), TimeUnit.MILLISECONDS);
                checkCancelled();
                checkAttestation();
                remainingMs = session.delayMs() - elapsedMs(delayStart);
            }
            // Pace completed media and bounded policy waits. No network call
            // or lock is held while playback catches up. Always honor explicit backoff.
            if (playhead != null) {
                final long started = System.nanoTime();
                final long priorPause = log == null ? 0 : log.totalPausedMs();
                boolean waited = false;
                while (true) {
                    checkCancelled();
                    checkAttestation();
                    final long pausedMs = log == null ? 0 : log.totalPausedMs() - priorPause;
                    final long waitMs = session.readaheadWaitMs(playhead.getAsLong(),
                            elapsedMs(requestStartedNanos), pausedMs);
                    if (waitMs == 0) {
                        break;
                    }
                    waited = true;
                    final long pollMs = Math.max(25, Math.min(waitMs, WAIT_POLL_MS));
                    cancelled.await(pollMs, TimeUnit.MILLISECONDS);
                }
                if (waited) {
                    record(SabrLog.Event.READAHEAD_WAIT_MS, elapsedMs(started));
                    if (log != null && log.totalPausedMs() > priorPause) {
                        record(SabrLog.Event.PAUSE_WAIT_MS, log.totalPausedMs() - priorPause);
                    }
                }
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted during SABR backoff");
        }
        checkCancelled();
        exchange();
    }

    // Prevent automatic replay of the session body on a follow-up request.
    private static final class SessionBody extends RequestBody {
        private final byte[] bytes;

        SessionBody(final byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public boolean isOneShot() {
            return true;
        }

        @Override
        public MediaType contentType() {
            return MediaType.get("application/x-protobuf");
        }

        @Override
        public long contentLength() {
            return bytes.length;
        }

        @Override
        public void writeTo(@NonNull final BufferedSink sink) throws IOException {
            sink.write(bytes);
        }
    }

    @Override
    public long open(@NonNull final DataSpec spec) throws IOException {
        if (session != null || !TRACK_URI.equals(spec.uri.toString())
                || spec.length != C.LENGTH_UNSET || spec.httpBody != null
                || spec.httpMethod != DataSpec.HTTP_METHOD_GET
                || !accepts(spec)) {
            throw new IOException("Expected an unbounded SABR track request");
        }
        cancelled = new CountDownLatch(1);
        // The player can activate the lab after open. Check the live plan at the gap.
        soloAudio = track.audio && buffers == null && playhead != null
                && spec.position == 0 && log != null;
        session = new SabrSession(track, spec.position,
                soloAudio ? log::claimLateAudioWait : null);
        publication = buffers == null ? null : buffers.open(track, spec.position);
        firstBytes = false;
        logCall = 0;
        record(SabrLog.Event.OPEN, spec.position);
        requestNumber = 0;
        transferInitializing(spec);
        try {
            exchange();
            uri = spec.uri;
            transferStarted(spec);
            return C.LENGTH_UNSET;
        } catch (final IOException error) {
            final IOException failure = playbackFailure(error);
            record(SabrLog.Event.OPEN_FAILED, requestNumber);
            close();
            throw failure;
        } catch (final RuntimeException error) {
            record(SabrLog.Event.OPEN_FAILED, requestNumber);
            close();
            throw error;
        }
    }

    @Override
    public int read(@NonNull final byte[] buffer, final int offset, final int length)
            throws IOException {
        if (reader == null) {
            throw new IOException("SABR source is not open");
        }
        try {
            while (true) {
                checkCancelled();
                final int count = reader.read(buffer, offset, length);
                if (count > 0) {
                    responseBytes += count;
                    if (!firstBytes) {
                        record(SabrLog.Event.FIRST_BYTES, count);
                        firstBytes = true;
                    }
                    bytesTransferred(count);
                }
                if (count != C.RESULT_END_OF_INPUT || responseReported) {
                    return count;
                }
                // Only expose selected segments once this response has ended cleanly.
                if (log != null && log.enabled() && session.receivedSegment()) {
                    log.mediaEnd(track.audio, logCall, session);
                }
                if (publication != null) {
                    publication.publish(session);
                }
                if (session.complete()) {
                    // A comparison may be copied before ExoPlayer closes the final response.
                    reportResponse();
                    return count;
                }
                nextResponse();
            }
        } catch (final UmpTrackReader.ProtectionException error) {
            if (error.attestationRequired) {
                // Share only the explicit terminal requirement, not a pending or accepted state.
                attestation.requireAttestation();
                if (log != null) {
                    log.attestationRequired(track.audio, requestNumber - 1, session, logCall);
                }
            }
            record(SabrLog.Event.READ_FAILED, requestNumber);
            final boolean pendingWithoutMedia = reader != null && reader.outcome()
                    == UmpTrackReader.Outcome.PROTECTION_PENDING_NO_COMPLETE_MEDIA;
            close();
            throw new ProtectionFailure(error, error.attestationRequired, pendingWithoutMedia);
        } catch (final UmpTrackReader.ControlException error) {
            record(SabrLog.Event.READ_FAILED, requestNumber);
            close();
            throw new ControlFailure(error);
        } catch (final UmpTrackReader.IncompleteTrackException error) {
            // A clean EOF is not proof of successful media delivery. Do not replay this POST.
            final boolean required = attestation.requiresAttestation();
            final SabrLog opening = requestNumber == 1 && active == this && !firstBytes
                    ? log : null;
            record(SabrLog.Event.READ_FAILED, requestNumber);
            close();
            if (required) {
                throw new ProtectionFailure(error, true);
            }
            throw new IncompleteTrackException(opening, error);
        } catch (final IOException error) {
            if (reader != null && pending != null && log != null && log.enabled()) {
                log.bodyFailed(track.audio, logCall, failure(pending, error),
                        responseBytes, elapsedMs(requestStartedNanos));
            }
            final IOException failure = playbackFailure(error);
            record(SabrLog.Event.READ_FAILED, requestNumber);
            close();
            throw failure;
        } catch (final RuntimeException error) {
            record(SabrLog.Event.READ_FAILED, requestNumber);
            close();
            throw error;
        }
    }

    @Override
    @Nullable
    public Uri getUri() {
        return uri;
    }

    /** Interrupt a blocked HTTP exchange from another thread. */
    public void cancel() {
        final var open = publication;
        if (open != null) {
            open.close();
        }
        final CountDownLatch latch = cancelled;
        if (latch != null) {
            latch.countDown();
        }
        final Call call = pending;
        if (call != null) {
            call.cancel();
        }
    }

    private void reportResponse() {
        if (responseReported) {
            return;
        }
        responseReported = true;
        if (reader != null && log != null && log.enabled()) {
            log.umpResponse(track.audio, requestNumber - 1, reader, active.proofDiagnostics,
                    logCall, responseBytes, elapsedMs(requestStartedNanos));
        }
        if (responseBytes > 0) {
            record(SabrLog.Event.TRACK_BYTES, responseBytes);
        }
    }

    private void closeResponse() {
        if (response != null) {
            reportResponse();
            response.close();
            response = null;
        }
        pending = null;
        reader = null;
    }

    @Override
    public void close() {
        if (publication != null) {
            publication.close();
            publication = null;
        }
        closeResponse();
        if (trackClient != null) {
            trackClient.connectionPool().evictAll();
            trackClient = null;
        }
        session = null;
        resetRoute();
        if (uri != null) {
            uri = null;
            transferEnded();
        }
    }
}

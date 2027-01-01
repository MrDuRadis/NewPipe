// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;
import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

/** Bounded, per-source diagnostics. No free text, URLs, track objects or exceptions. */
public final class SabrLog {
    private static final int START_LIMIT = 40;
    private static final int TAIL_LIMIT = 76;
    private static volatile long generation;
    @Nullable private static volatile SabrLog current;

    public enum Event {
        BUFFERING, READY, ENDED, IDLE, FIRST_FRAME, PLAYER_ERROR, PLAYER_HTTP,
        OPEN, BAD_TYPE, OPEN_FAILED, READ_FAILED, FIRST_BYTES, RENEW,
        DIRECT_FALLBACK, DIRECT_RESOLVE, RECOVERY_UNAVAILABLE, RECOVERY_TOO_LATE,
        TRACK_BYTES, SESSION_DELAY_MS, ATTACHED, PLAY_REQUESTED, PAUSE_REQUESTED,
        PLAYING, NOT_PLAYING, ATTESTATION_BLOCKED, READAHEAD_WAIT_MS, POLICY_RESUME_AT_MS,
        POLICY_STALLED
    }

    enum BodyType {
        UMP, HTML, JSON, TEXT, OTHER, UNKNOWN
    }

    enum Failure {
        CANCELLED, TIMEOUT, DNS, TLS, CONNECT, NO_ROUTE, SOCKET, EOF, PROTOCOL, SERVICE, IO
    }

    private final ArrayDeque<String> startup = new ArrayDeque<>();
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

    public SabrLog(@Nullable final WebSabrSession.Status status, final boolean audioOnly) {
        this.audioOnly = audioOnly;
        extraction = status == null ? "UNKNOWN" : status.name();
    }

    public static synchronized void reset() {
        generation++;
        current = null;
    }

    public static synchronized void activate(@Nullable final SabrLog log) {
        if (log != null && log.epoch == generation) {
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
        if (event == Event.READY || event == Event.FIRST_FRAME) {
            started = true;
        }
        add("player " + event + " posMs=" + positionMs + " code=" + code);
    }

    void track(final boolean audio, final Event event, final long value) {
        add((audio ? "audio " : "video ") + event + " " + value);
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

    synchronized void request(final boolean audio, final long number, final int itag,
                              final long positionMs, final int segment,
                              final long playerTimeMs, final int targetMs,
                              @Nullable final PoTokenDiagnostics diagnostics,
                              @Nullable final SabrTrackBuffers.Snapshot peer) {
        requests++;
        add(label(audio) + "REQUEST " + number + " itag=" + itag
                + " endMs=" + positionMs + " lastSegment=" + segment
                + " playerTimeMs=" + playerTimeMs + " targetMs=" + targetMs
                + (peer == null ? "" : " peerItag=" + peer.track.itag
                + " peerEndMs=" + peer.endMs + " peerLastSegment=" + peer.lastSegment)
                + proof(diagnostics));
    }

    synchronized void response(final boolean audio, final long number, final int code,
                               final long waitMs, final BodyType type, final long length,
                               final boolean http2, final SabrCallTrace trace) {
        if (code == 403) {
            denials++;
        }
        add(label(audio) + "HTTP " + code + " rn=" + number + " headersMs=" + waitMs
                + " type=" + type + " declaredBytes=" + length + " h2=" + http2
                + trace.connectionInfo());
    }

    void attestationRequired(final boolean audio, final long number, final SabrSession session) {
        add(label(audio) + "ATTESTATION_REQUIRED rn=" + number
                + " requestPositionMs=" + session.requestPositionMs()
                + " endMs=" + session.endMs() + " lastSegment=" + session.lastSegment());
    }

    void umpResponse(final boolean audio, final long number, final UmpTrackReader reader,
                     @Nullable final PoTokenDiagnostics diagnostics) {
        add(label(audio) + "UMP_RESPONSE rn=" + number + " " + reader.diagnostics()
                + proof(diagnostics));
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

    void failed(final boolean audio, final long number, final long waitMs, final Failure kind,
                final SabrCallTrace trace) {
        add(label(audio) + "CALL_FAILED rn=" + number + " waitMs=" + waitMs + " kind=" + kind
                + trace.failureInfo());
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
        if (events.size() == TAIL_LIMIT) {
            events.removeFirst();
            removed++;
        }
        events.addLast(line);
    }

    private long elapsed() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - created);
    }

    public synchronized String snapshot() {
        if (!enabled()) {
            return "";
        }
        final StringBuilder result = new StringBuilder("mode=")
                .append(audioOnly ? "audio" : "video").append(" extraction=").append(extraction)
                .append(" selected=").append(fallback == 0 ? "SABR" : "direct")
                .append(" initial=").append(initiallyDirect ? "direct" : "SABR")
                .append(" requests=").append(requests).append(" denied403=").append(denials)
                .append(" elapsedMs=").append(elapsed()).append(" dropped=").append(removed);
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

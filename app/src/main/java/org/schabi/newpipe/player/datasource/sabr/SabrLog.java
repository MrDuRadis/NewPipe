// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

/** Bounded, per-source diagnostics. No free text, URLs, track objects or exceptions. */
public final class SabrLog {
    private static final int LIMIT = 48;
    private static volatile long generation;
    @Nullable private static volatile SabrLog current;

    public enum Event {
        BUFFERING, READY, ENDED, IDLE, SNAPSHOT, FIRST_FRAME, PLAYER_ERROR, PLAYER_HTTP,
        OPEN, REQUEST, HTTP, BAD_TYPE, OPEN_FAILED, READ_FAILED, FIRST_BYTES, RENEW,
        DIRECT_FALLBACK
    }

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
        fallback = fallbackResource;
    }

    public synchronized int fallback() {
        return fallback;
    }

    public synchronized boolean useDirectOnStartup(final int reason, final long positionMs) {
        if (!enabled() || started || fallback != 0) {
            return false;
        }
        fallback = reason;
        player(Event.DIRECT_FALLBACK, positionMs, 403);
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

    private synchronized void add(final String entry) {
        if (!enabled()) {
            return;
        }
        if (events.size() == LIMIT) {
            events.removeFirst();
            removed++;
        }
        events.addLast("+" + elapsed() + "ms " + entry);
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
                .append(" elapsedMs=").append(elapsed()).append(" dropped=").append(removed);
        for (final String entry : events) {
            result.append('\n').append(entry);
        }
        return result.toString();
    }
}

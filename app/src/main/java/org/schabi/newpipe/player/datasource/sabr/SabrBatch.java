// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;

/** Process-local experiments. Only activated items enter a batch, never queue preloads. */
public final class SabrBatch {
    public static final int LIMIT = 20;
    private static final ArrayDeque<Trial> HISTORY = new ArrayDeque<>();
    static final Options AUDIO_PROBE = new Options(AudioMode.A_BASELINE, false);
    static final Options AUDIO_CLOCK = new Options(AudioMode.B_ELAPSED, false);
    @Nullable private static Options pendingAudio;
    @Nullable private static AudioLaunch selectedAudio;
    private static int evicted;
    @Nullable private static SabrLog attached;
    @Nullable private static SabrLog recording;
    @Nullable private static Options options;

    private SabrBatch() { }

    public enum AudioMode {
        A_BASELINE, B_ELAPSED, C_RATE
    }

    public enum CloseReason {
        SOURCE_CHANGED, SOURCE_DETACHED, PLAYER_REPLACED, PLAYER_RELEASED,
        QUEUE_BLOCKED, SETTINGS_CHANGED
    }

    public enum Speed {
        PLAYER(0f), SLOW(0.75f), NORMAL(1f), FAST(1.25f), HALF(0.5f);

        public final float value;

        Speed(final float value) {
            this.value = value;
        }
    }

    public static final class Options {
        public final Speed speed;
        public final boolean dense;
        public final boolean pause30;
        public final boolean pause90;
        @Nullable final AudioMode audioMode;

        public Options(final Speed speed, final boolean dense, final boolean pause30,
                       final boolean pause90) {
            this.speed = speed;
            this.dense = dense;
            this.pause30 = pause30;
            this.pause90 = pause90;
            audioMode = null;
        }

        private Options(final AudioMode mode, final boolean halfSpeed) {
            speed = halfSpeed && mode != AudioMode.A_BASELINE ? Speed.HALF : Speed.NORMAL;
            dense = true;
            pause30 = false;
            pause90 = true;
            audioMode = mode;
        }

        @Override
        public String toString() {
            return "speedPreset=" + speed + " intervalMs=" + (dense ? 1000 : 5000)
                    + " pause30=" + pause30 + " pause90=" + pause90;
        }
    }

    // Freeze plain text on transition. No references to players, contexts or media.
    private static final class Trial {
        private final String sessionKey;
        @Nullable private final String audioKey;
        private final String full;
        private final String summary;

        Trial(final SabrLog log, final CloseReason reason) {
            synchronized (log) {
                sessionKey = log.sessionKey;
                audioKey = log.audioTrialKey();
                full = log.render(true, reason);
                summary = log.render(false, reason);
            }
        }
    }

    @Nullable
    public static synchronized Options options() {
        return options;
    }

    public static synchronized int size() {
        return HISTORY.size() + (recording == null ? 0 : 1);
    }

    public static synchronized int omitted() {
        return evicted;
    }

    public static synchronized boolean audioArmed() {
        return pendingAudio != null;
    }

    // Resolution runs off the player thread. Keep only a session key, never the source.
    // A delayed resolver can only update its own launch, even after cancellation or rearming.
    public static final class AudioLaunch {
        @Nullable private volatile String sessionKey;

        private AudioLaunch() { }

        public void bind(final SabrLog log) {
            sessionKey = log.sessionKey;
        }
    }

    @Nullable
    public static synchronized AudioLaunch selectAudio() {
        selectedAudio = pendingAudio == null ? null : new AudioLaunch();
        return selectedAudio;
    }

    // Only activation of the selected background item consumes the request.
    public static void armAudio(final boolean arm) {
        armAudio(arm, false);
    }

    public static synchronized void armAudio(final boolean arm, final boolean includeElapsed) {
        final Options trial = includeElapsed ? AUDIO_CLOCK : AUDIO_PROBE;
        pendingAudio = arm ? trial : null;
        selectedAudio = null;
    }

    public static synchronized void armAudio(final AudioMode mode, final boolean halfSpeed) {
        pendingAudio = new Options(mode, halfSpeed);
        selectedAudio = null;
    }

    static boolean isAudioProbe(@Nullable final Options trial) {
        return trial != null && trial.audioMode != null;
    }

    static synchronized void activate(@Nullable final SabrLog log) {
        if (attached != log) {
            finish(log == null ? CloseReason.SOURCE_DETACHED : CloseReason.SOURCE_CHANGED);
            attached = log;
            if (pendingAudio != null && selectedAudio != null && log != null
                    && log.sessionKey.equals(selectedAudio.sessionKey)
                    && log.audioOnly() && log.enabled() && !log.finished()) {
                start(pendingAudio);
                pendingAudio = null;
                selectedAudio = null;
            } else {
                start(options);
            }
        }
    }

    public static synchronized void detach(final CloseReason reason) {
        finish(reason);
        attached = null;
    }

    public static synchronized void configure(@Nullable final Options next) {
        options = next;
        // General collection preferences apply to the next item during a one-shot trial.
        // Clear still explicitly drops the current trial and its history.
        if (recording != null && isAudioProbe(recording.plan()) && !recording.finished()) {
            return;
        }
        if (next == null || (recording != null && recording.finished())) {
            finish(CloseReason.SETTINGS_CHANGED);
        }
        start(next);
    }

    private static void start(@Nullable final Options next) {
        if (next == null || attached == null || !attached.enabled() || attached.finished()) {
            return;
        }
        // A reattached source already contains all its earlier events. Replace its
        // frozen snapshot instead of counting this same source twice.
        HISTORY.removeIf(trial -> trial.sessionKey.equals(attached.sessionKey));
        if (HISTORY.size() == LIMIT) {
            HISTORY.removeFirst();
            evicted++;
        }
        recording = attached;
        recording.configure(next);
    }

    private static void finish(final CloseReason reason) {
        if (recording != null) {
            HISTORY.addLast(new Trial(recording, reason));
            recording.configure(null);
            recording = null;
        }
    }

    public static synchronized void clear() {
        if (recording != null) {
            recording.configure(null);
        }
        recording = null;
        options = null;
        pendingAudio = null;
        selectedAudio = null;
        HISTORY.clear();
        evicted = 0;
    }

    static synchronized void reset() {
        clear();
        attached = null;
    }

    private static void compareAudio(final StringBuilder out, @Nullable final String previous,
                                     @Nullable final String current) {
        if (previous != null && current != null) {
            out.append("videoVsPreviousAudio=");
            if ("unknown".equals(previous) || "unknown".equals(current)) {
                out.append("UNKNOWN");
            } else {
                out.append(previous.equals(current) ? "SAME" : "DIFFERENT");
            }
            out.append('\n');
        }
    }

    public static synchronized String export(final boolean detailed) {
        if (size() == 0) {
            return "";
        }
        final StringBuilder out = new StringBuilder("trials=").append(size())
                .append(" evicted=").append(evicted).append(" detail=").append(detailed);
        int sequence = evicted;
        String previousAudio = null;
        for (final Trial trial : HISTORY) {
            sequence++;
            out.append("\n\n--- trial=").append(sequence).append(" closed ---\n");
            compareAudio(out, previousAudio, trial.audioKey);
            if (trial.audioKey != null) {
                previousAudio = trial.audioKey;
            }
            out.append(detailed ? trial.full : trial.summary);
        }
        if (recording != null) {
            out.append("\n\n--- trial=").append(sequence + 1).append(" current ---\n");
            compareAudio(out, previousAudio, recording.audioTrialKey());
            out.append(detailed ? recording.snapshot() : recording.summary());
        }
        return out.toString();
    }
}

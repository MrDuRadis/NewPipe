/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** One refresh, including its failure, shared only by the loaders of one media source. */
final class SabrRenewal {
    static final class Tracks {
        final SabrDataSource audio;
        @Nullable final SabrDataSource video;

        Tracks(final SabrDataSource audio, @Nullable final SabrDataSource video)
                throws IOException {
            if (!audio.isAudio() || (video != null && !audio.pairsWith(video))) {
                throw new IOException("Inconsistent SABR selection");
            }
            this.audio = audio;
            this.video = video;
        }

        private boolean replaces(final Tracks old) {
            return audio.replaces(old.audio) && (old.video == null ? video == null
                    : video != null && video.replaces(old.video));
        }
    }

    private final FutureTask<Tracks> task;

    SabrRenewal(final Tracks original, final Callable<Tracks> refresh) {
        task = new FutureTask<>(() -> {
            final Tracks fresh = refresh.call();
            if (fresh == null || !fresh.replaces(original)) {
                throw new IOException("Incompatible SABR selection");
            }
            return fresh;
        });
    }

    SabrDataSource replacement(final boolean audio) throws IOException {
        // Only the first loader runs the extraction. No synchronized lock during network I/O.
        task.run();
        try {
            final Tracks tracks = task.get();
            if (audio) {
                return tracks.audio;
            }
            if (tracks.video == null) {
                throw new IOException("Missing SABR video track");
            }
            return tracks.video;
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted during SABR renewal");
        } catch (final ExecutionException failed) {
            // Extractor exceptions can include signed URLs. Do not copy them into player errors.
            if (failed.getCause() instanceof Error error) {
                throw error;
            }
            throw new IOException("Could not renew the selected SABR tracks");
        }
    }
}

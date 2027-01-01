/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.NonNull;

import com.google.android.exoplayer2.source.CompositeSequenceableLoader;
import com.google.android.exoplayer2.source.CompositeSequenceableLoaderFactory;
import com.google.android.exoplayer2.source.SequenceableLoader;

import java.util.function.LongSupplier;

/**
 * One position for all tracks of this source. ExoPlayer supplies period time on its
 * playback thread. Loader threads only read the latest snapshot, including after a
 * pause or an in-buffer seek. Negative preroll is not a position in this item.
 */
final class SabrPlayhead implements CompositeSequenceableLoaderFactory, LongSupplier {
    private volatile long positionMs = -1;

    @Override
    public long getAsLong() {
        return positionMs;
    }

    private void update(final long positionUs) {
        positionMs = positionUs < 0 ? -1 : positionUs / 1000;
    }

    @Override
    @NonNull
    public SequenceableLoader createCompositeSequenceableLoader(
            @NonNull final SequenceableLoader... loaders) {
        final var delegate = new CompositeSequenceableLoader(loaders);
        return new SequenceableLoader() {
            @Override
            public long getBufferedPositionUs() {
                return delegate.getBufferedPositionUs();
            }

            @Override
            public long getNextLoadPositionUs() {
                return delegate.getNextLoadPositionUs();
            }

            @Override
            public boolean continueLoading(final long positionUs) {
                update(positionUs);
                return delegate.continueLoading(positionUs);
            }

            @Override
            public boolean isLoading() {
                return delegate.isLoading();
            }

            @Override
            public void reevaluateBuffer(final long positionUs) {
                update(positionUs);
                delegate.reevaluateBuffer(positionUs);
            }
        };
    }
}

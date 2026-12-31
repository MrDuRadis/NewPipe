/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.extractor.DefaultExtractorInput;
import com.google.android.exoplayer2.extractor.DummyTrackOutput;
import com.google.android.exoplayer2.extractor.Extractor;
import com.google.android.exoplayer2.extractor.ExtractorOutput;
import com.google.android.exoplayer2.extractor.PositionHolder;
import com.google.android.exoplayer2.extractor.SeekMap;
import com.google.android.exoplayer2.extractor.SeekPoint;
import com.google.android.exoplayer2.extractor.TrackOutput;
import com.google.android.exoplayer2.extractor.mp4.FragmentedMp4Extractor;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.MergingMediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaExtractor;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.DataReader;
import com.google.android.exoplayer2.upstream.DefaultLoadErrorHandlingPolicy;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Builds an uncached on-demand source from one WEB session and selected fMP4 tracks. */
public final class SabrMediaSource {
    private SabrMediaSource() {
    }

    public static MediaSource create(final long durationMs, final SabrDataSource audio,
                                     @Nullable final SabrDataSource video) {
        return create(durationMs, audio, video, null);
    }

    static MediaSource create(final long durationMs, final SabrDataSource audio,
                              @Nullable final SabrDataSource video,
                              @Nullable final SabrRenewal renewal) {
        return create(durationMs, audio, video, renewal, null);
    }

    static MediaSource create(final long durationMs, final SabrDataSource audio,
                              @Nullable final SabrDataSource video,
                              @Nullable final SabrRenewal renewal, @Nullable final Object tag) {
        if (!audio.isAudio()) {
            throw new IllegalArgumentException("Expected matching SABR audio and video");
        }
        final SabrAttestationState attestation = new SabrAttestationState();
        final SabrPlayhead playhead = new SabrPlayhead();
        final SabrTrackBuffers buffers = video == null ? null : audio.pairedBuffers(video);
        final MediaSource sound = single(durationMs, audio, renewal, tag, attestation, playhead,
                buffers);
        // Keep the same playback clock hook in audio-only mode.
        if (video == null) {
            return new MergingMediaSource(false, false, playhead, sound);
        }
        return new MergingMediaSource(false, false, playhead,
                single(durationMs, video, renewal, tag, attestation, playhead, buffers), sound);
    }

    private static MediaSource single(final long durationMs, final SabrDataSource source,
                                      @Nullable final SabrRenewal renewal,
                                      @Nullable final Object tag,
                                      final SabrAttestationState attestation,
                                      final SabrPlayhead playhead,
                                      @Nullable final SabrTrackBuffers buffers) {
        final TimelineIndex index = new TimelineIndex(durationMs);
        final int type = source.isAudio() ? C.TRACK_TYPE_AUDIO : C.TRACK_TYPE_VIDEO;
        return new ProgressiveMediaSource.Factory(
                () -> source.forPlayback(durationMs, renewal, attestation, playhead, buffers),
                playerId -> new Mp4Reader(index, type))
                .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(0) {
                    @Override
                    public long getRetryDelayMsFor(@NonNull final LoadErrorInfo info) {
                        // A progressive retry uses a byte position, invalid for SABR.
                        return C.TIME_UNSET;
                    }
                })
                .createMediaSource(new MediaItem.Builder().setUri(SabrDataSource.TRACK_URI)
                        .setTag(tag).build());
    }

    // Only the paired data source interprets this logical position as milliseconds.
    // The MP4 reader always starts at byte zero of a fresh initialization segment.
    static final class TimelineIndex implements SeekMap {
        private final long durationUs;

        TimelineIndex(final long durationMs) {
            if (durationMs <= 0 || durationMs > Long.MAX_VALUE / 1000) {
                throw new IllegalArgumentException("Invalid SABR duration");
            }
            durationUs = durationMs * 1000;
        }

        @Override
        public boolean isSeekable() {
            return true;
        }

        @Override
        public long getDurationUs() {
            return durationUs;
        }

        @Override
        @NonNull
        public SeekPoints getSeekPoints(final long timeUs) {
            final long targetUs = Math.max(0, Math.min(timeUs, durationUs - 1));
            return new SeekPoints(new SeekPoint(targetUs, targetUs / 1000));
        }
    }

    private static final class Mp4Reader implements ProgressiveMediaExtractor, ExtractorOutput {
        private final TimelineIndex index;
        private final int type;
        private FragmentedMp4Extractor extractor;
        private DefaultExtractorInput input;
        private ExtractorOutput output;
        private long logicalStart;
        private boolean invalidTrack;
        private int trackId = C.INDEX_UNSET;

        Mp4Reader(final TimelineIndex index, final int type) {
            this.index = index;
            this.type = type;
        }

        @Override
        public void init(@NonNull final DataReader reader, @NonNull final Uri uri,
                         @NonNull final Map<String, List<String>> headers,
                         final long position, final long length,
                         @NonNull final ExtractorOutput target) {
            release();
            logicalStart = position;
            input = new DefaultExtractorInput(reader, 0, C.LENGTH_UNSET);
            output = target;
            output.seekMap(index);
            extractor = new FragmentedMp4Extractor();
            extractor.init(this);
        }

        @Override
        public void seek(final long position, final long seekTimeUs) {
            extractor.seek(0, seekTimeUs);
        }

        @Override
        public int read(@NonNull final PositionHolder holder) throws IOException {
            final int result = extractor.read(input, holder);
            if (result == Extractor.RESULT_SEEK || invalidTrack) {
                throw new IOException("Unexpected SABR MP4 layout");
            }
            return result;
        }

        @Override
        public long getCurrentInputPosition() {
            return input == null ? C.INDEX_UNSET : logicalStart + input.getPosition();
        }

        @Override
        public void release() {
            if (extractor != null) {
                extractor.release();
                extractor = null;
                input = null;
                output = null;
            }
        }

        @Override
        public void disableSeekingOnMp3Streams() {
            // This reader accepts fragmented MP4 only.
        }

        @Override
        @NonNull
        public TrackOutput track(final int id, final int trackType) {
            if (type != trackType || (trackId != C.INDEX_UNSET && trackId != id)) {
                invalidTrack = true;
                return new DummyTrackOutput();
            }
            trackId = id;
            return output.track(id, trackType);
        }

        @Override
        public void endTracks() {
            if (trackId == C.INDEX_UNSET) {
                invalidTrack = true;
            } else {
                output.endTracks();
            }
        }

        @Override
        public void seekMap(@NonNull final SeekMap ignored) {
            // The local MP4 index cannot address bytes in a subsequent WEB response.
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.resolver;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import com.google.android.exoplayer2.source.MediaSource;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseAudioStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;
import org.schabi.newpipe.player.datasource.sabr.SabrExtractorAdapter;
import org.schabi.newpipe.player.mediaitem.StreamInfoTag;
import org.schabi.newpipe.player.stream.StreamCatalog;
import org.schabi.newpipe.util.ListHelper;

import java.io.IOException;
import java.util.List;

/** Choose a single WEB session before playback. No fallback after an HTTP request. */
public final class SabrPlayback {
    private SabrPlayback() { }

    public static boolean isEnabled(final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(context.getString(R.string.web_sabr_key), false);
    }

    @Nullable
    static MediaSource resolve(final Context context, final StreamInfo info,
                               @Nullable final String language,
                               @Nullable final VideoPlaybackResolver.QualityResolver quality,
                               @Nullable final String resolution) {
        if (!isEnabled(context)) {
            return null;
        }
        final StreamCatalog web = StreamCatalog.web(info);
        if (web.getManifest() == null || web.getAudioStreams().isEmpty()) {
            return null;
        }
        final var audio = ListHelper.getFilteredAudioStreams(context, web.getAudioStreams());
        final int sound = ListHelper.getAudioFormatIndex(context, audio, language);
        if (sound < 0 || sound >= audio.size() || (language != null
                && !language.equals(audio.get(sound).getAudioTrackId()))) {
            return null;
        }
        final var track = (BaseAudioStream) audio.get(sound).getTrack();
        try {
            if (quality == null) {
                return SabrExtractorAdapter.mediaSource(info, web.getManifest(), track, null,
                        StreamInfoTag.of(info, audio, sound));
            }
            final var video = ListHelper.getSortedStreamVideosList(context, List.of(),
                    ListHelper.getPlayableStreams(web.getVideoOnlyStreams(), info.getServiceId()),
                    false, true);
            if (video.isEmpty()) {
                return null;
            }
            final int picture = resolution == null ? quality.getDefaultResolutionIndex(video)
                    : quality.getOverrideResolutionIndex(video, resolution);
            if (picture < 0 || picture >= video.size() || (resolution != null
                    && !resolution.equals(video.get(picture).getResolution()))) {
                return null;
            }
            return SabrExtractorAdapter.mediaSource(info, web.getManifest(), track,
                    (BaseVideoStream) video.get(picture).getTrack(),
                    StreamInfoTag.of(info, video, picture, audio, sound));
        } catch (final IOException | IllegalArgumentException invalidSelection) {
            // No media was requested. Let the caller try the independent URI streams.
            return null;
        }
    }
}

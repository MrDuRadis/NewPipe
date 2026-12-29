/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.source.MediaSource;

import org.schabi.newpipe.extractor.services.youtube.stream.Itag;
import org.schabi.newpipe.extractor.services.youtube.stream.SabrData;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseDemuxedStream;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeSabrStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.HttpDeliverySource;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.UriObject;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseAudioStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;
import org.schabi.newpipe.extractor.stream.mediaformat.AudioMediaFormat;
import org.schabi.newpipe.extractor.stream.mediaformat.VideoMediaFormat;

import java.io.IOException;
import java.util.List;

import okhttp3.Call;
import okio.ByteString;

/** Typed integration boundary for the refactored stream API. */
public final class SabrExtractorAdapter {
    private SabrExtractorAdapter() {
    }

    /** Select audio only or pair it with the requested video from the same manifest. */
    public static MediaSource mediaSource(final StreamInfo info, final YoutubeSabrStream stream,
                                          final BaseAudioStream audio,
                                          @Nullable final BaseVideoStream video)
            throws IOException {
        if (info.getStreams().stream().noneMatch(candidate -> candidate == stream)
                || audio.getMediaFormat() != AudioMediaFormat.M4A
                || !(audio instanceof YoutubeBaseDemuxedStream sound)) {
            throw new IOException("Expected an extracted SABR manifest with MP4 audio");
        }
        final SabrDataSource audioSource = openTrack(info.getId(), stream, sound);
        long duration = durationMs(sound, info);
        SabrDataSource videoSource = null;
        if (video != null) {
            if (video.getMediaFormat() != VideoMediaFormat.MP4
                    || !(video instanceof YoutubeBaseDemuxedStream picture)) {
                throw new IOException("Expected MP4 video");
            }
            videoSource = openTrack(info.getId(), stream, picture);
            duration = Math.min(duration, durationMs(picture, info));
        }
        return SabrMediaSource.create(duration, audioSource, videoSource);
    }

    private static long durationMs(final YoutubeBaseDemuxedStream track, final StreamInfo info)
            throws IOException {
        final Long duration = track.getItag().approximateDuration;
        if (duration != null && duration > 0 && duration <= Long.MAX_VALUE / 1000) {
            return duration;
        }
        if (info.getDuration() <= 0 || info.getDuration() > Long.MAX_VALUE / 1000000) {
            throw new IOException("Missing SABR duration");
        }
        return info.getDuration() * 1000;
    }

    public static SabrDataSource openTrack(final String videoId, final YoutubeSabrStream stream,
                                           final YoutubeBaseDemuxedStream selected)
            throws IOException {
        return create(videoId, stream, selected, null);
    }

    static SabrDataSource create(final String videoId, final YoutubeSabrStream stream,
                                 final YoutubeBaseDemuxedStream selected,
                                 final Call.Factory testCalls) throws IOException {
        final boolean audio = member(stream.getDemuxedAudioStreams(), selected);
        if (audio == member(stream.getDemuxedVideoStreams(), selected)) {
            throw new IOException("Track does not belong to one stream group");
        }
        if (!(stream.getDeliverySource() instanceof HttpDeliverySource http)
                || http.getHttpMethod() != HttpDeliverySource.HttpMethod.POST) {
            throw new IOException("Expected an HTTP POST delivery source");
        }
        final UriObject uri = http.getUri();
        final long expiry = uri.getExpirationTimestamp();
        if (expiry >= 0 && expiry <= System.currentTimeMillis() / 1000L) {
            throw new SabrDataSource.ExpiredSessionException();
        }
        final SabrData data = stream.getSabrData();
        final Itag itag = selected.getItag();
        if (data.getClientId() != 1 || itag.targetDurationSec != null) {
            throw new IOException("Expected an on-demand WEB stream");
        }
        final SabrTrack track = new SabrTrack(videoId, itag.id,
                itag.lastModifiedTimestamp == null ? 0 : itag.lastModifiedTimestamp,
                itag.xtags == null ? "" : itag.xtags, audio,
                data.getClientId(), data.getClientVersion());
        final byte[] config = decode(data.getUstreamerConfig());
        final byte[] token = decode(stream.getPoToken());
        return testCalls == null
                ? new SabrDataSource(uri.getUri(), track, config, token)
                : new SabrDataSource(uri.getUri(), track, config, token, testCalls);
    }

    private static boolean member(final List<?> candidates,
                                  final YoutubeBaseDemuxedStream selected) {
        // Equal format IDs can occur in two independent WEB sessions.
        return candidates.stream().anyMatch(candidate -> candidate == selected);
    }

    private static byte[] decode(final String value) throws IOException {
        final ByteString decoded = value == null ? null : ByteString.decodeBase64(value);
        if (decoded == null || decoded.size() == 0) {
            throw new IOException("Missing or malformed SABR session data");
        }
        return decoded.toByteArray();
    }
}

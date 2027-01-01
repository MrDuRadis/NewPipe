/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.schabi.newpipe.extractor.ServiceList.YouTube;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.source.MediaSource;

import org.schabi.newpipe.extractor.services.youtube.stream.Itag;
import org.schabi.newpipe.extractor.services.youtube.stream.SabrData;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseDemuxedStream;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeSabrStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.HttpDeliverySource;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.UriObject;
import org.schabi.newpipe.extractor.stream.interfaces.Stream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseAudioStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;
import org.schabi.newpipe.extractor.stream.mediaformat.AudioMediaFormat;
import org.schabi.newpipe.extractor.stream.mediaformat.VideoMediaFormat;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

import okhttp3.Call;
import okio.ByteString;

/** Typed integration boundary for the refactored stream API. */
public final class SabrExtractorAdapter {
    private SabrExtractorAdapter() {
    }

    public static MediaSource mediaSource(final StreamInfo info, final YoutubeSabrStream stream,
                                          final BaseAudioStream audio,
                                          @Nullable final BaseVideoStream video,
                                          final Object tag) throws IOException {
        return mediaSource(info, stream, audio, video, tag, null);
    }

    /**
     * Select audio only or pair it with the requested video from the same manifest.
     * @param info original extraction
     * @param stream WEB manifest belonging to this extraction
     * @param audio selected M4A track
     * @param video selected AVC track, or null for background playback
     * @param tag metadata used by the playback queue
     * @param log optional, per-source playback diagnostics
     * @return a source for the selected tracks
     * @throws IOException if the session or selection is invalid
     */
    public static MediaSource mediaSource(final StreamInfo info, final YoutubeSabrStream stream,
                                          final BaseAudioStream audio,
                                          @Nullable final BaseVideoStream video,
                                          final Object tag, @Nullable final SabrLog log)
            throws IOException {
        if (info.getStreams().stream().noneMatch(candidate -> candidate == stream)
                || audio.getMediaFormat() != AudioMediaFormat.M4A
                || !(audio instanceof YoutubeBaseDemuxedStream sound)) {
            throw new IOException("Expected an extracted SABR manifest with MP4 audio");
        }
        final SabrDataSource audioSource = openTrack(info.getId(), stream, sound);
        audioSource.attachLog(log);
        long duration = durationMs(sound, info);
        SabrDataSource videoSource = null;
        final Itag selectedVideo;
        if (video != null) {
            if (video.getMediaFormat() != VideoMediaFormat.MP4
                    || !(video instanceof YoutubeBaseDemuxedStream picture)) {
                throw new IOException("Expected MP4 video");
            }
            selectedVideo = picture.getItag();
            videoSource = openTrack(info.getId(), stream, picture);
            videoSource.attachLog(log);
            duration = Math.min(duration, durationMs(picture, info));
        } else {
            selectedVideo = null;
        }
        final String videoId = info.getId();
        final Itag selectedAudio = sound.getItag();
        final SabrRenewal.Tracks original = new SabrRenewal.Tracks(audioSource, videoSource);
        final SabrRenewal renewal = new SabrRenewal(original,
                () -> refresh(videoId, selectedAudio, selectedVideo));
        return SabrMediaSource.create(duration, audioSource, videoSource, renewal, tag);
    }

    // Run once on a loader thread. Let the extractor use its registered WEB provider.
    static SabrRenewal.Tracks refresh(final String videoId, final Itag audio,
                                      @Nullable final Itag video) throws Exception {
        if (!videoId.matches("[A-Za-z0-9_-]{11}")) {
            throw new IOException("Invalid video identity");
        }
        final var extractor = YouTube.getStreamExtractor(
                "https://www.youtube.com/watch?v=" + videoId);
        extractor.fetchPage();
        if (!videoId.equals(extractor.getId())) {
            throw new IOException("Video changed during SABR renewal");
        }
        YoutubeSabrStream manifest = null;
        for (final Stream candidate : extractor.getStreams()) {
            if (candidate instanceof YoutubeSabrStream sabr
                    && sabr.getSabrData().getClientId() == 1) {
                if (manifest != null) {
                    throw new IOException("Ambiguous WEB session");
                }
                manifest = sabr;
            }
        }
        if (manifest == null) {
            throw new IOException("No WEB session available");
        }
        final SabrDataSource sound = openTrack(videoId, manifest,
                match(manifest.getDemuxedAudioStreams(), audio));
        final SabrDataSource picture = video == null ? null : openTrack(videoId, manifest,
                match(manifest.getDemuxedVideoStreams(), video));
        return new SabrRenewal.Tracks(sound, picture);
    }

    private static YoutubeBaseDemuxedStream match(final List<?> candidates, final Itag selected)
            throws IOException {
        YoutubeBaseDemuxedStream result = null;
        for (final Object candidate : candidates) {
            if (!(candidate instanceof YoutubeBaseDemuxedStream track)) {
                continue;
            }
            final Itag itag = track.getItag();
            if (selected.id.equals(itag.id) && Objects.equals(selected.xtags, itag.xtags)
                    && selected.lastModifiedTimestamp != null
                    && selected.lastModifiedTimestamp.equals(itag.lastModifiedTimestamp)) {
                if (result != null) {
                    throw new IOException("Ambiguous SABR format");
                }
                result = track;
            }
        }
        if (result == null) {
            throw new IOException("Selected SABR format unavailable");
        }
        return result;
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
        final SabrDataSource source = testCalls == null
                ? new SabrDataSource(uri.getUri(), track, config, token)
                : new SabrDataSource(uri.getUri(), track, config, token, testCalls);
        source.attachDeliveryHeaders(http.getHttpHeaders());
        source.attachProofDiagnostics(data.getProofDiagnostics());
        return source;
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

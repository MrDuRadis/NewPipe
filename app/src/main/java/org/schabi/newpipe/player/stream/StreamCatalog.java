// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.stream;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseDemuxedStream;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeSabrStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.StreamingProtocol;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.HttpDeliverySource;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.UriDeliverySource;
import org.schabi.newpipe.extractor.stream.interfaces.ManifestStream;
import org.schabi.newpipe.extractor.stream.interfaces.MuxedStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseAudioStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseSubtitlesStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;
import org.schabi.newpipe.extractor.stream.mediaformat.AudioMediaFormat;
import org.schabi.newpipe.extractor.stream.mediaformat.VideoMediaFormat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Project the extractor's typed streams into the app's quality and language menus. */
public final class StreamCatalog {
    private final List<AudioStream> audio = new ArrayList<>();
    private final List<VideoStream> video = new ArrayList<>();
    private final List<VideoStream> videoOnly = new ArrayList<>();
    private final List<SubtitlesStream> captions = new ArrayList<>();
    private String dash = "";
    private String hls = "";
    private YoutubeSabrStream manifest;

    private StreamCatalog() { }

    public static StreamCatalog direct(final StreamInfo info) {
        return direct(info.getStreams());
    }

    /**
     * Only ordinary GET sources may be handed to external players or download code.
     * @param streams typed streams from one extraction
     * @return ordinary streams grouped for the app
     */
    public static StreamCatalog direct(
            final List<org.schabi.newpipe.extractor.stream.interfaces.Stream> streams) {
        final StreamCatalog result = new StreamCatalog();
        for (final var source : streams) {
            if (source instanceof YoutubeSabrStream
                    || !(source.getDeliverySource() instanceof UriDeliverySource uri)
                    || (uri instanceof HttpDeliverySource http
                    && http.getHttpMethod() != HttpDeliverySource.HttpMethod.GET)) {
                continue;
            }
            final String url = uri.getUri().getUri();
            if (!(url.startsWith("https://") || url.startsWith("http://"))) {
                continue;
            }
            final StreamingProtocol protocol = source.getStreamingProtocol();
            if (source instanceof ManifestStream) {
                if (protocol == StreamingProtocol.DASH && result.dash.isEmpty()) {
                    result.dash = url;
                } else if (protocol == StreamingProtocol.HLS && result.hls.isEmpty()) {
                    result.hls = url;
                }
                continue;
            }
            if (protocol == StreamingProtocol.CUSTOM) {
                continue;
            }
            // YouTube describes separate files with byte ranges as DASH. Its manifest
            // creator consumes the underlying progressive URL and the original track.
            final DeliveryMethod method;
            if (source instanceof YoutubeBaseDemuxedStream yt) {
                method = yt.getItag().targetDurationSec == null
                        ? DeliveryMethod.PROGRESSIVE_HTTP : DeliveryMethod.DASH;
            } else if (protocol == StreamingProtocol.HLS) {
                method = DeliveryMethod.HLS;
            } else if (protocol == StreamingProtocol.DASH) {
                method = DeliveryMethod.DASH;
            } else {
                method = DeliveryMethod.PROGRESSIVE_HTTP;
            }
            if (source instanceof BaseAudioStream sound) {
                result.addAudio(sound, url, method);
            } else if (source instanceof BaseVideoStream picture) {
                result.addVideo(picture, url, method, picture.getId(), true);
            } else if (source instanceof MuxedStream mux) {
                final var pictures = mux.getDemuxedVideoStreams();
                if (pictures != null && !pictures.isEmpty()) {
                    result.addVideo(pictures.get(0), url, method, mux.getId(), false);
                } else {
                    result.video.add(new VideoStream(mux.getId(), url, null,
                            VideoStream.RESOLUTION_UNKNOWN, false, method, null));
                }
            } else if (source instanceof BaseSubtitlesStream text
                    && method == DeliveryMethod.PROGRESSIVE_HTTP) {
                result.addCaption(text, url);
            }
        }
        return result;
    }

    /**
     * A separate selection prevents combining audio and video from different sessions.
     * @param info metadata and streams for a single item
     * @return eligible tracks from at most one WEB session
     */
    public static StreamCatalog web(final StreamInfo info) {
        final StreamCatalog result = new StreamCatalog();
        if (info.getStreamType() != StreamType.VIDEO_STREAM) {
            return result;
        }
        for (final var source : info.getStreams()) {
            if (!(source instanceof YoutubeSabrStream sabr)
                    || sabr.getSabrData().getClientId() != 1) {
                continue;
            }
            if (result.manifest != null) {
                return new StreamCatalog();
            }
            result.manifest = sabr;
            for (final var track : sabr.getDemuxedAudioStreams()) {
                if (track.getMediaFormat() == AudioMediaFormat.M4A
                        && (track.getChannelsCount() == null || track.getChannelsCount() <= 2)) {
                    result.addAudio(track, "", DeliveryMethod.SABR);
                }
            }
            for (final var track : sabr.getDemuxedVideoStreams()) {
                if (track.getMediaFormat() == VideoMediaFormat.MP4
                        && track.getProjectionType() == BaseVideoStream.ProjectionType.RECTANGULAR
                        && !Boolean.TRUE.equals(track.isHdr())
                        && track.getCodec() != null && track.getCodec().startsWith("avc1")) {
                    result.addVideo(track, "", DeliveryMethod.SABR, track.getId(), true);
                }
            }
        }
        return result;
    }

    private void addAudio(final BaseAudioStream track, final String url,
                          final DeliveryMethod method) {
        final MediaFormat format = track.getMediaFormat() == AudioMediaFormat.WEBM
                ? MediaFormat.WEBMA : MediaFormat.valueOf(track.getMediaFormat().name());
        final Locale locale = track.getLocale();
        final String language = locale == null ? track.getName() : locale.toLanguageTag();
        final String key = language == null && track.getTrackType() == null ? null
                : Objects.toString(language, "") + "." + Objects.toString(track.getTrackType(), "");
        final Integer rate = track.getAverageBitrate();
        final int kbps = rate == null ? AudioStream.UNKNOWN_BITRATE
                : rate >= 1000 ? rate / 1000 : rate;
        audio.add(new AudioStream(url, format, kbps, key, method, track));
    }

    private void addVideo(final BaseVideoStream track, final String url,
                          final DeliveryMethod method, final String id, final boolean separate) {
        final MediaFormat format = switch (track.getMediaFormat()) {
            case MP4 -> MediaFormat.MPEG_4;
            case THREE_GPP -> MediaFormat.v3GPP;
            case WEBM -> MediaFormat.WEBM;
        };
        final Integer height = track.getHeight();
        final Integer width = track.getWidth();
        final Integer fps = track.getFramerate();
        final String label = height == null ? VideoStream.RESOLUTION_UNKNOWN
                : (width == null ? height : Math.min(width, height)) + "p"
                + (fps != null && fps > 30 ? fps : "");
        (separate ? videoOnly : video).add(
                new VideoStream(id, url, format, label, separate, method, track));
    }

    private void addCaption(final BaseSubtitlesStream text, final String url) {
        final MediaFormat format = switch (text.getMediaFormat()) {
            case WEBVTT -> MediaFormat.VTT;
            case TTML -> MediaFormat.TTML;
            case SRT -> MediaFormat.SRT;
            default -> null;
        };
        if (format != null) {
            captions.add(new SubtitlesStream(url, format,
                    text.getLocale() == null ? Locale.ROOT : text.getLocale(), text.getName(),
                    Boolean.TRUE.equals(text.isAutomaticallyServiceGenerated())));
        }
    }

    public List<AudioStream> getAudioStreams() {
        return audio;
    }

    public List<VideoStream> getVideoStreams() {
        return video;
    }

    public List<VideoStream> getVideoOnlyStreams() {
        return videoOnly;
    }

    public List<SubtitlesStream> getSubtitles() {
        return captions;
    }

    public String getDashMpdUrl() {
        return dash;
    }

    public String getHlsUrl() {
        return hls;
    }

    public YoutubeSabrStream getManifest() {
        return manifest;
    }
}

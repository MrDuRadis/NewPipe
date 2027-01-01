// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.stream;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseAudioStream;

import java.util.Locale;

public final class AudioStream extends Stream {
    public static final int UNKNOWN_BITRATE = -1;
    private final int bitrate;
    private final String trackId;
    private final Locale locale;
    private final AudioTrackType type;

    AudioStream(final String url, final MediaFormat format, final int kbps,
                final String trackId, final DeliveryMethod method, final BaseAudioStream track) {
        super(track.getId(), url, format, method, track);
        bitrate = kbps;
        this.trackId = trackId;
        locale = track.getLocale();
        type = track.getTrackType();
    }

    public AudioStream(final String id, final String url, final MediaFormat format,
                       final int kbps, final String trackId, final Locale locale,
                       final AudioTrackType type) {
        super(id, url, format, DeliveryMethod.PROGRESSIVE_HTTP, null);
        bitrate = kbps;
        this.trackId = trackId;
        this.locale = locale;
        this.type = type;
    }

    public int getAverageBitrate() {
        return bitrate;
    }

    public String getAudioTrackId() {
        return trackId;
    }

    public Locale getAudioLocale() {
        return locale;
    }

    public AudioTrackType getAudioTrackType() {
        return type;
    }

    public String getAudioTrackName() {
        return getTrack() == null ? null : getTrack().getName();
    }
}

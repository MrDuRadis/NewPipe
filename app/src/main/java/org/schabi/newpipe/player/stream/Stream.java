// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.stream;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.services.youtube.stream.Itag;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseDemuxedStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseStream;

import java.io.Serializable;

/** App selection metadata. Never expose a SABR endpoint as a playable or downloadable URL. */
public abstract class Stream implements Serializable {
    private final String id;
    private final String url;
    private final MediaFormat format;
    private final DeliveryMethod method;
    private final BaseStream track;

    Stream(final String id, final String url, final MediaFormat format,
           final DeliveryMethod method, final BaseStream track) {
        this.id = id == null ? "" : id;
        this.url = url;
        this.format = format;
        this.method = method;
        this.track = track;
    }

    public String getId() {
        return id;
    }

    public String getContent() {
        return url;
    }

    public MediaFormat getFormat() {
        return format;
    }

    public int getFormatId() {
        return format == null ? -1 : format.id;
    }

    public DeliveryMethod getDeliveryMethod() {
        return method;
    }

    public boolean isUrl() {
        return method != DeliveryMethod.SABR;
    }

    public String getManifestUrl() {
        return null;
    }

    public BaseStream getTrack() {
        return track;
    }

    public YoutubeBaseDemuxedStream youtubeTrack() {
        return track instanceof YoutubeBaseDemuxedStream yt ? yt : null;
    }

    public Itag getItagItem() {
        return youtubeTrack() == null ? null : youtubeTrack().getItag();
    }
}

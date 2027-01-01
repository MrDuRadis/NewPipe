// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.stream;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;

public final class VideoStream extends Stream {
    public static final String RESOLUTION_UNKNOWN = "";
    private final String resolution;
    private final boolean videoOnly;

    public VideoStream(final String id, final String url, final MediaFormat format,
                       final String resolution, final boolean videoOnly,
                       final DeliveryMethod method, final BaseVideoStream track) {
        super(id, url, format, method, track);
        this.resolution = resolution;
        this.videoOnly = videoOnly;
    }

    public String getResolution() {
        return resolution;
    }

    public boolean isVideoOnly() {
        return videoOnly;
    }
}

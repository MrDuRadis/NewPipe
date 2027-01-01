/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

/** Immutable format and WEB client identity for one SABR request. */
public final class SabrTrack {
    final String videoId;
    final int itag;
    final long lastModified;
    final String xtags;
    final boolean audio;
    final int clientId;
    final String clientVersion;

    public SabrTrack(final String videoId, final int itag, final long lastModified,
                     final String xtags, final boolean audio, final int clientId,
                     final String clientVersion) {
        if (videoId == null || videoId.isEmpty() || itag <= 0 || lastModified < 0
                || xtags == null || clientId <= 0
                || clientVersion == null || clientVersion.isEmpty()) {
            throw new IllegalArgumentException("Invalid SABR track or client");
        }
        this.videoId = videoId;
        this.itag = itag;
        this.lastModified = lastModified;
        this.xtags = xtags;
        this.audio = audio;
        this.clientId = clientId;
        this.clientVersion = clientVersion;
    }

    boolean matches(final SabrWire.Header header) {
        return itag == header.itag && videoId.equals(header.videoId)
                && (lastModified == 0 || lastModified == header.lastModified)
                && xtags.equals(header.xtags == null ? "" : header.xtags);
    }
}

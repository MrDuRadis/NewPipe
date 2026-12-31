/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

/**
 * One pair per media source. Only immutable format and completed range metadata
 * cross the loader boundary. Each open owns its own publication slot.
 */
final class SabrTrackBuffers {
    static final class Snapshot {
        final SabrTrack track;
        final long startMs;
        final long endMs;
        final int firstSegment;
        final int lastSegment;

        Snapshot(final SabrTrack track, final SabrSession session) {
            this.track = track;
            startMs = session == null ? 0 : session.startMs();
            endMs = session == null ? 0 : session.endMs();
            firstSegment = session == null ? 0 : session.firstSegment();
            lastSegment = session == null ? 0 : session.lastSegment();
        }
    }

    private final Snapshot audio;
    private final Snapshot video;
    private volatile Open audioOpen;
    private volatile Open videoOpen;

    SabrTrackBuffers(final SabrTrack sound, final SabrTrack picture) {
        audio = new Snapshot(sound, null);
        video = new Snapshot(picture, null);
    }

    Open open(final SabrTrack track, final long requestedMs) {
        if (track != (track.audio ? audio.track : video.track)) {
            throw new IllegalArgumentException("Unrelated SABR track");
        }
        final Open result = new Open(track, requestedMs);
        if (track.audio) {
            audioOpen = result;
        } else {
            videoOpen = result;
        }
        return result;
    }

    final class Open {
        private final SabrTrack track;
        private final long requestedMs;
        private volatile Snapshot published;
        private volatile boolean closed;

        private Open(final SabrTrack track, final long requestedMs) {
            this.track = track;
            this.requestedMs = requestedMs;
        }

        void publish(final SabrSession session) {
            if (session.lastSegment() > 0) {
                published = new Snapshot(track, session);
            }
        }

        Snapshot peer(final long positionMs) {
            final Snapshot selection = track.audio ? video : audio;
            final Open other = track.audio ? videoOpen : audioOpen;
            if (closed || other == null || other.requestedMs != requestedMs
                    || this != (track.audio ? audioOpen : videoOpen)) {
                return selection;
            }
            final Snapshot range = other.published;
            if (range == null || other.closed || positionMs < range.startMs
                    || positionMs >= range.endMs) {
                return selection;
            }
            return range;
        }

        void close() {
            closed = true;
        }
    }
}

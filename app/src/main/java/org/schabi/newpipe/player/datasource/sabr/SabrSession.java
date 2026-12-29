/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import com.google.protobuf.CodedInputStream;

import java.io.IOException;

/**
 * One sequential VOD track from a requested time. Only MEDIA_END commits a segment.
 * Any failure aborts this instance. Never reuse its state for another open.
 */
final class SabrSession {
    private static final int MAX_BACKOFF_MS = 30000;
    private final SabrTrack track;
    private int finalSegment = -1;
    private int firstSegment;
    private long startMs;
    private int lastSegment;
    private boolean initialized;
    private long endMs;
    private byte[] cookie;
    private int delayMs;
    private long lastModified = -1;
    private SabrWire.Header pending;

    SabrSession(final SabrTrack track) {
        this(track, 0);
    }

    SabrSession(final SabrTrack track, final long positionMs) {
        this.track = track;
        endMs = positionMs;
    }

    void metadata(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        final SabrWire.Header format = new SabrWire.Header();
        long last = -1;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 10:
                    format.videoId = input.readStringRequireUtf8();
                    break;
                case 18:
                    SabrWire.readFormat(format,
                            CodedInputStream.newInstance(input.readByteArray()));
                    break;
                case 32:
                    last = input.readInt64();
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        if (format.itag != track.itag) {
            return;
        }
        checkIdentity(format);
        if (last < 1 || last > Integer.MAX_VALUE
                || (finalSegment != -1 && last != finalSegment)) {
            throw new IOException("Invalid SABR final segment");
        }
        finalSegment = (int) last;
    }

    void policy(final byte[] bytes) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(bytes);
        int backoff = 0;
        byte[] nextCookie = null;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            switch (tag) {
                case 32:
                    backoff = input.readInt32();
                    if (backoff < 0 || backoff > MAX_BACKOFF_MS) {
                        throw new IOException("Unsupported SABR backoff");
                    }
                    break;
                case 58:
                    nextCookie = input.readByteArray();
                    break;
                case 66:
                    if (!track.videoId.equals(input.readStringRequireUtf8())) {
                        throw new IOException("Unrelated SABR policy");
                    }
                    break;
                case 72:
                    if (input.readBool()) {
                        throw new IOException("SABR session restart required");
                    }
                    break;
                default:
                    SabrWire.skip(input, tag);
                    break;
            }
        }
        delayMs = backoff;
        cookie = nextCookie;
    }

    private void checkIdentity(final SabrWire.Header header) throws IOException {
        if (!track.matches(header) || (lastModified >= 0 && lastModified != header.lastModified)) {
            throw new IOException("SABR format changed");
        }
        lastModified = header.lastModified;
    }

    void start(final SabrWire.Header header) throws IOException {
        checkIdentity(header);
        if (finalSegment < 1 || header.partial || header.compressed || header.length <= 0) {
            throw new IOException("Missing SABR metadata or unsupported segment");
        }
        if (header.initialization) {
            if (initialized || header.number > 0) {
                throw new IOException("Unexpected SABR initialization");
            }
        } else {
            checkSegment(header);
        }
        pending = header;
    }

    private void checkSegment(final SabrWire.Header header) throws IOException {
        if (!initialized || header.number < 1 || header.number > finalSegment
                || header.startMs < 0 || header.durationMs <= 0
                || header.durationMs > Long.MAX_VALUE - header.startMs
                || header.startMs + header.durationMs <= endMs) {
            throw new IOException("Invalid SABR segment");
        }
        if (lastSegment == 0) {
            // A cold seek starts at the segment containing the requested time.
            if (header.startMs > endMs || (endMs == 0 && header.number != 1)) {
                throw new IOException("SABR response missed the requested position");
            }
        } else if (header.number != lastSegment + 1
                || Math.abs(header.startMs - endMs) > 1) {
            throw new IOException("Non-contiguous SABR segment");
        }
    }

    void finish() {
        if (pending.initialization) {
            initialized = true;
        } else {
            if (lastSegment == 0) {
                firstSegment = pending.number;
                startMs = pending.startMs;
            }
            lastSegment = pending.number;
            endMs = pending.startMs + pending.durationMs;
        }
        pending = null;
    }

    int firstSegment() {
        return firstSegment;
    }

    long startMs() {
        return startMs;
    }

    void resetPolicy() {
        // Only confirmed segment boundaries survive a credential change.
        cookie = null;
        delayMs = 0;
    }

    boolean complete() {
        return lastSegment == finalSegment;
    }

    boolean initialized() {
        return initialized;
    }

    int lastSegment() {
        return lastSegment;
    }

    long endMs() {
        return endMs;
    }

    byte[] cookie() {
        return cookie;
    }

    int delayMs() {
        return delayMs;
    }
}

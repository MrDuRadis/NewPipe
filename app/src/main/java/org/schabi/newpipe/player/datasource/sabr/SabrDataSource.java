/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSpec;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

/**
 * One initial WEB exchange. EOF means the response ended, not that playback is complete.
 * Keep this source out of progressive playback and persistent caches.
 */
public final class SabrDataSource extends BaseDataSource {
    public static final String TRACK_URI = "sabr://track";
    private static final String UMP = "application/vnd.yt-ump";
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(30, TimeUnit.SECONDS)
            .build();

    private final SabrTrack track;
    private final Call.Factory calls;
    private final Request request;
    @Nullable private volatile Call pending;
    @Nullable private Response response;
    @Nullable private UmpTrackReader reader;
    @Nullable private Uri uri;

    public SabrDataSource(final String endpoint, final SabrTrack track,
                          final byte[] config, final byte[] token) throws IOException {
        this(endpoint, track, config, token, CLIENT);
    }

    SabrDataSource(final String endpoint, final SabrTrack track,
                   final byte[] config, final byte[] token,
                   final Call.Factory calls) throws IOException {
        super(true);
        this.calls = calls;
        this.track = track;
        final HttpUrl url = HttpUrl.parse(endpoint);
        if (url == null || !url.isHttps() || url.port() != 443
                || !url.host().endsWith(".googlevideo.com")
                || !url.encodedPath().equals("/videoplayback")
                || !url.username().isEmpty() || !url.password().isEmpty()
                || url.fragment() != null || url.queryParameter("pot") != null) {
            throw new IOException("Invalid SABR destination");
        }
        request = new Request.Builder()
                .url(url)
                .header("Accept", UMP)
                .header("Accept-Encoding", "identity")
                .post(new SessionBody(SabrWire.initialRequest(track, config, token)))
                .build();
    }

    // Prevent automatic replay of the session body on a follow-up request.
    private static final class SessionBody extends RequestBody {
        private final byte[] bytes;

        SessionBody(final byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public boolean isOneShot() {
            return true;
        }

        @Override
        public MediaType contentType() {
            return MediaType.get("application/x-protobuf");
        }

        @Override
        public long contentLength() {
            return bytes.length;
        }

        @Override
        public void writeTo(@NonNull final BufferedSink sink) throws IOException {
            sink.write(bytes);
        }
    }

    @Override
    public long open(@NonNull final DataSpec spec) throws IOException {
        if (pending != null || !TRACK_URI.equals(spec.uri.toString()) || spec.position != 0
                || spec.length != C.LENGTH_UNSET || spec.httpBody != null
                || spec.httpMethod != DataSpec.HTTP_METHOD_GET
                || !spec.httpRequestHeaders.isEmpty()) {
            throw new IOException("Expected an unbounded SABR track request");
        }
        transferInitializing(spec);
        final Call call = calls.newCall(request);
        pending = call;
        try {
            response = call.execute();
            if (response.code() != 200) {
                throw new IOException("SABR HTTP " + response.code());
            }
            final MediaType type = response.body().contentType();
            if (type == null || !UMP.equalsIgnoreCase(type.type() + "/" + type.subtype())) {
                throw new IOException("Unexpected SABR response type");
            }
            reader = new UmpTrackReader(response.body().byteStream(), track);
            uri = spec.uri;
            transferStarted(spec);
            return C.LENGTH_UNSET;
        } catch (final IOException | RuntimeException error) {
            close();
            throw error;
        }
    }

    @Override
    public int read(@NonNull final byte[] buffer, final int offset, final int length)
            throws IOException {
        if (reader == null) {
            throw new IOException("SABR source is not open");
        }
        final int count = reader.read(buffer, offset, length);
        if (count > 0) {
            bytesTransferred(count);
        }
        return count;
    }

    @Override
    @Nullable
    public Uri getUri() {
        return uri;
    }

    /** Interrupt a blocked HTTP exchange from another thread. */
    public void cancel() {
        final Call call = pending;
        if (call != null) {
            call.cancel();
        }
    }

    @Override
    public void close() {
        if (response != null) {
            response.close();
            response = null;
        }
        pending = null;
        reader = null;
        if (uri != null) {
            uri = null;
            transferEnded();
        }
    }
}

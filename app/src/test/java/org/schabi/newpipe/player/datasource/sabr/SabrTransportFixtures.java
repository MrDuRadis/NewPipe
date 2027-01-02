/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.AUDIO;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import android.net.Uri;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.DataSpec;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

final class SabrTransportFixtures {
    private SabrTransportFixtures() { }

    static final String ENDPOINT = "https://r1.googlevideo.com/videoplayback?sig=fake";
    static final String UMP = "application/vnd.yt-ump";

    static DataSpec spec() {
        final Uri uri = mock(Uri.class);
        when(uri.toString()).thenReturn(SabrDataSource.TRACK_URI);
        return new DataSpec.Builder().setUri(uri).build();
    }

    static Response response(final Request request, final int status, final String type) {
        return response(request, status, type, join(initial(1), segment(1, 0, 12)));
    }

    static byte[] join(final byte[]... parts) {
        final Buffer buffer = new Buffer();
        for (final byte[] part : parts) {
            buffer.write(part);
        }
        return buffer.readByteArray();
    }

    static byte[] messageField(final byte[] message, final int field)
            throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(message);
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == (field << 3 | 2)) {
                return input.readByteArray();
            }
            SabrWire.skip(input, tag);
        }
        throw new AssertionError("Missing fixture field " + field);
    }

    static long numericField(final byte[] message, final int field) throws IOException {
        final CodedInputStream input = CodedInputStream.newInstance(message);
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == (field << 3)) {
                return input.readInt64();
            }
            SabrWire.skip(input, tag);
        }
        throw new AssertionError("Missing number " + field);
    }

    static byte[] timedSegment(final int number, final long start, final long duration)
            throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final CodedOutputStream header = CodedOutputStream.newInstance(bytes);
        header.writeUInt32(1, 2);
        header.writeString(2, "v");
        header.writeInt32(3, 42);
        header.writeInt32(9, number);
        header.writeInt64(11, start);
        header.writeInt64(12, duration);
        header.writeInt64(14, 1);
        header.flush();
        return join(bytes(20, bytes.size()), bytes.toByteArray(),
                bytes(21, 2, 2, number, 22, 1, 2));
    }

    static byte[] initial(final int last) {
        return bytes(42, 9, 10, 1, 'v', 18, 2, 8, 42, 32, last,
                20, 11, 8, 1, 18, 1, 'v', 24, 42, 64, 1, 112, 1,
                21, 2, 1, 11, 22, 1, 1);
    }

    static byte[] segment(final int index, final int start, final int value) {
        return bytes(20, 15, 8, 2, 18, 1, 'v', 24, 42, 72, index,
                88, start, 96, 10, 112, 1, 21, 2, 2, value, 22, 1, 2);
    }

    static Response response(final Request request, final int status,
                                     final String type, final byte[] payload) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture")
                .body(ResponseBody.create(payload, MediaType.get(type))).build();
    }

    static SabrDataSource source(final Call.Factory calls) throws IOException {
        return new SabrDataSource(ENDPOINT, AUDIO, bytes(5), bytes(6), calls);
    }

    static final class Script implements Call.Factory {
        private final byte[][] responses;
        final List<Request> requests = new ArrayList<>();

        Script(final byte[]... responses) {
            this.responses = responses;
        }

        @Override
        public Call newCall(final Request request) {
            final int index = requests.size();
            requests.add(request);
            if (index >= responses.length) {
                throw new AssertionError("Unexpected extra SABR exchange");
            }
            final Call call = mock(Call.class);
            final byte[] payload = responses[index];
            try {
                when(call.execute()).thenReturn(payload == null
                        ? response(request, 403, "text/html")
                        : response(request, 200, UMP, payload));
            } catch (final IOException error) {
                throw new AssertionError(error);
            }
            return call;
        }

        byte[] body(final int index) throws IOException {
            final Buffer buffer = new Buffer();
            requests.get(index).body().writeTo(buffer);
            return buffer.readByteArray();
        }
    }

    static byte[] drain(final SabrDataSource source) throws IOException {
        final Buffer result = new Buffer();
        final byte[] buffer = new byte[8];
        int count;
        while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
            result.write(buffer, 0, count);
        }
        return result.readByteArray();
    }
}

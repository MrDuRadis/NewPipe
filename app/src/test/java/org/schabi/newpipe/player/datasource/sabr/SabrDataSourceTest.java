/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.AUDIO;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import android.net.Uri;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.TransferListener;

import org.junit.Test;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

public final class SabrDataSourceTest {
    private static final String ENDPOINT = "https://r1.googlevideo.com/videoplayback?sig=fake";
    private static final String UMP = "application/vnd.yt-ump";

    private static DataSpec spec() {
        final Uri uri = mock(Uri.class);
        when(uri.toString()).thenReturn(SabrDataSource.TRACK_URI);
        return new DataSpec.Builder().setUri(uri).build();
    }

    private static Response response(final Request request, final int status, final String type) {
        final byte[] payload = bytes(20, 7, 8, 1, 18, 1, 'v', 24, 42,
                21, 3, 1, 11, 12, 22, 1, 1);
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture")
                .body(ResponseBody.create(payload, MediaType.get(type))).build();
    }

    private static SabrDataSource source(final Call.Factory calls) throws IOException {
        return new SabrDataSource(ENDPOINT, AUDIO, bytes(5), bytes(6), calls);
    }

    @Test
    public void sendsSessionOnlyInBodyAndDeliversOnlyMediaToPlayer() throws IOException {
        final Call call = mock(Call.class);
        final SabrDataSource source = source(request -> {
            assertEquals(ENDPOINT, request.url().toString());
            assertEquals("POST", request.method());
            assertEquals(UMP, request.header("Accept"));
            assertNull(request.header("Cookie"));
            assertTrue(request.body().isOneShot());
            final Buffer body = new Buffer();
            try {
                request.body().writeTo(body);
                assertArrayEquals(SabrWire.initialRequest(AUDIO, bytes(5), bytes(6)),
                        body.readByteArray());
                when(call.execute()).thenReturn(response(request, 200, UMP));
            } catch (final IOException error) {
                throw new AssertionError(error);
            }
            return call;
        });
        final TransferListener listener = mock(TransferListener.class);
        source.addTransferListener(listener);
        final DataSpec spec = spec();
        assertEquals(C.LENGTH_UNSET, source.open(spec));
        assertSame(spec.uri, source.getUri());
        final byte[] buffer = new byte[8];
        assertEquals(2, source.read(buffer, 1, 7));
        assertArrayEquals(bytes(0, 11, 12, 0, 0, 0, 0, 0), buffer);
        assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, 8));
        source.cancel();
        verify(call).cancel();
        source.close();
        source.close();
        assertNull(source.getUri());
        verify(listener).onTransferStart(source, spec, true);
        verify(listener).onBytesTransferred(source, spec, true, 2);
        verify(listener).onTransferEnd(source, spec, true);
    }

    @Test
    public void refusesOtherDestinationsBeforeMakingACall() {
        for (final String endpoint : new String[]{
                "http://r1.googlevideo.com/videoplayback",
                "https://r1.googlevideo.com.example.org/videoplayback",
                "https://evilgooglevideo.com/videoplayback",
                "https://a@r1.googlevideo.com/videoplayback",
                "https://r1.googlevideo.com:8443/videoplayback",
                "https://r1.googlevideo.com/other",
                ENDPOINT + "#fragment", ENDPOINT + "&pot=fake"}) {
            assertThrows(IOException.class,
                    () -> new SabrDataSource(endpoint, AUDIO, bytes(5), bytes(6)));
        }
    }

    @Test
    public void refusesRangesAndCallerHeadersBeforeSending() throws IOException {
        final SabrDataSource source = source(request -> {
            throw new AssertionError("Unexpected call");
        });
        assertThrows(IOException.class, () -> source.open(spec().subrange(1)));
        assertThrows(IOException.class, () -> source.open(spec().buildUpon().setLength(8).build()));
        assertThrows(IOException.class, () -> source.open(spec().buildUpon()
                .setHttpRequestHeaders(java.util.Collections.singletonMap("Cookie", "x"))
                .build()));
    }

    @Test
    public void failsClosedOnRedirectDenialAndWrongType() throws IOException {
        for (final int status : new int[]{302, 403, 200}) {
            final Call call = mock(Call.class);
            final SabrDataSource source = source(request -> {
                try {
                    when(call.execute()).thenReturn(response(request, status, "text/html"));
                } catch (final IOException error) {
                    throw new AssertionError(error);
                }
                return call;
            });
            final IOException failure = assertThrows(IOException.class, () -> source.open(spec()));
            assertEquals(status == 200 ? "Unexpected SABR response type" : "SABR HTTP " + status,
                    failure.getMessage());
            assertNull(source.getUri());
            verify(call).execute();
            source.close();
        }
    }
}

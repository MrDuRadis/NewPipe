/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.AUDIO;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import android.net.Uri;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.TransferListener;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.NoRouteToHostException;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Call;
import okhttp3.Connection;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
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
        return response(request, status, type, join(initial(1), segment(1, 0, 12)));
    }

    private static byte[] join(final byte[]... parts) {
        final Buffer buffer = new Buffer();
        for (final byte[] part : parts) {
            buffer.write(part);
        }
        return buffer.readByteArray();
    }

    private static byte[] initial(final int last) {
        return bytes(42, 9, 10, 1, 'v', 18, 2, 8, 42, 32, last,
                20, 11, 8, 1, 18, 1, 'v', 24, 42, 64, 1, 112, 1,
                21, 2, 1, 11, 22, 1, 1);
    }

    private static byte[] segment(final int index, final int start, final int value) {
        return bytes(20, 15, 8, 2, 18, 1, 'v', 24, 42, 72, index,
                88, start, 96, 10, 112, 1, 21, 2, 2, value, 22, 1, 2);
    }

    private static Response response(final Request request, final int status,
                                     final String type, final byte[] payload) {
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
            assertEquals(ENDPOINT + "&rn=0", request.url().toString());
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
        assertEquals(1, source.read(buffer, 1, 7));
        assertEquals(1, source.read(buffer, 2, 6));
        assertArrayEquals(bytes(0, 11, 12, 0, 0, 0, 0, 0), buffer);
        assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, 8));
        source.cancel();
        verify(call).cancel();
        source.close();
        source.close();
        assertNull(source.getUri());
        verify(listener).onTransferStart(source, spec, true);
        verify(listener, times(2)).onBytesTransferred(source, spec, true, 1);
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
    private static final class Script implements Call.Factory {
        private final byte[][] responses;
        private final List<Request> requests = new ArrayList<>();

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

    private static byte[] drain(final SabrDataSource source) throws IOException {
        final Buffer result = new Buffer();
        final byte[] buffer = new byte[8];
        int count;
        while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
            result.write(buffer, 0, count);
        }
        return result.readByteArray();
    }

    @Test
    public void chainsResponsesUntilDeclaredEndAndResetsOnReopen() throws IOException {
        final Script script = new Script(
                join(initial(3), segment(1, 0, 12), bytes(35, 6, 58, 1, 77, 66, 1, 'v')),
                join(segment(2, 10, 13), segment(3, 20, 14)),
                join(initial(1), segment(1, 0, 15)));
        final SabrDataSource source = source(script);
        final DataSpec spec = spec();
        final TransferListener listener = mock(TransferListener.class);
        source.addTransferListener(listener);
        source.open(spec);
        assertArrayEquals(bytes(11, 12, 13, 14), drain(source));
        assertEquals(-1, source.read(new byte[1], 0, 1));
        source.close();
        verify(listener).onTransferStart(source, spec, true);
        verify(listener).onTransferEnd(source, spec, true);
        assertEquals(2, script.requests.size());
        assertEquals(ENDPOINT + "&rn=1", script.requests.get(1).url().toString());
        // Position, initialization, buffered range, config, selected track and context.
        assertArrayEquals(bytes(
                10, 6, 224, 1, 0, 192, 2, 1,
                18, 2, 8, 42,
                26, 21, 10, 2, 8, 42, 16, 0, 24, 10, 32, 1, 40, 1,
                50, 7, 8, 0, 16, 10, 24, 232, 7,
                42, 1, 5, 130, 1, 2, 8, 42,
                154, 1, 15, 10, 7, 128, 1, 1, 138, 1, 1, 'x', 18, 1, 6, 26, 1, 77),
                script.body(1));
        source.open(spec);
        assertArrayEquals(bytes(11, 15), drain(source));
        assertEquals(ENDPOINT + "&rn=0", script.requests.get(2).url().toString());
        assertArrayEquals(script.body(0), script.body(2));
        source.close();
    }

    @Test
    public void acceptsInitializationAloneThenRequiresProgress() throws IOException {
        final Script script = new Script(initial(1), segment(1, 0, 22));
        final SabrDataSource source = source(script);
        source.open(spec());
        assertArrayEquals(bytes(11, 22), drain(source));
        source.close();
        final SabrDataSource stalled = source(new Script(initial(1), bytes(35, 0)));
        stalled.open(spec());
        assertThrows(IOException.class, () -> drain(stalled));
        assertNull(stalled.getUri());
    }

    @Test
    public void stopsBeforeDeliveringDuplicatesGapsOrChangedMetadata() throws IOException {
        for (final byte[] invalid : new byte[][]{
                segment(1, 0, 99), segment(3, 20, 99), segment(2, 25, 99),
                initial(3), initial(2), bytes(42, 9, 10, 1, 'x', 18, 2, 8, 42, 32, 3)}) {
            final SabrDataSource source = source(new Script(
                    join(initial(3), segment(1, 0, 12)), invalid));
            source.open(spec());
            final byte[] data = new byte[1];
            assertEquals(1, source.read(data, 0, 1));
            assertEquals(1, source.read(data, 0, 1));
            assertThrows(IOException.class, () -> source.read(data, 0, 1));
            assertEquals(12, data[0]);
            assertNull(source.getUri());
        }
    }

    @Test
    public void openingDenialIsTypedAndDoesNotRepeatThePost() throws IOException {
        final Script script = new Script((byte[]) null);
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        final var denied = assertThrows(SabrDataSource.ForbiddenException.class,
                () -> source.open(spec()));
        assertSame(denied, SabrDataSource.ForbiddenException.find(new IOException(denied)));
        assertNull(SabrDataSource.ForbiddenException.find(new IOException("SABR HTTP 403")));
        assertTrue(denied.isOpeningOf(log));
        assertTrue(!denied.isOpeningOf(new SabrLog(null, true)));
        assertNull(source.getUri());
        assertEquals(1, script.requests.size());
        final String report = log.snapshot();
        assertTrue(report.contains("requests=1 denied403=1"));
        assertTrue(report.contains("audio REQUEST 0 itag=42 endMs=0 lastSegment=0"));
        assertTrue(report.contains("audio HTTP 403 rn=0 headersMs="));
        assertTrue(report.contains("audio SUMMARY calls=1 httpErrors=1 callFailures=0"));
        assertTrue(report.contains("audio OPEN_FAILED 0 lastCall=1"));
        assertTrue(report.contains("type=HTML declaredBytes="));
        assertTrue(report.contains("h2=false"));
        assertFalse(report.contains("text/html"));
        assertFalse(report.contains("googlevideo"));
        assertTrue(log.snapshot().contains("audio OPEN_FAILED"));
    }

    @Test
    public void reportsIncompleteOpeningResponseWithoutReplayingIt() throws IOException {
        final Script script = new Script(bytes(
                57, 12, 8, 13, 16, 1, 26, 2, 77, 78, 32, 1, 40, 2,
                67, 2, 8, 7, 35, 2, 32, 0));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.IncompleteTrackException.class,
                () -> drain(source));
        assertSame(failure, SabrDataSource.ResponseFailure.find(new IOException(failure)));
        assertTrue(failure.isOpeningOf(log));
        assertEquals(200, failure.responseCode());
        assertNull(source.getUri());
        assertEquals(1, script.requests.size());
        final String report = log.snapshot();
        assertTrue(report.contains("audio UMP_RESPONSE rn=0 outcome=NO_SELECTED_HEADER"));
        assertTrue(report.contains("parts=3 declaredPayloadBytes=16 mediaBytes=0"));
        assertTrue(report.contains("partSample=57:12,67:2,35:2"));
        assertTrue(report.contains("CONTEXT_UPDATE(type=13 scope=1"));
        assertTrue(report.contains("SNACKBAR(id=7)"));
        assertTrue(report.contains("backoffMs=0"));
        assertTrue(report.contains("requests=1 denied403=0"));
    }

    private static byte[] messageField(final byte[] message, final int field)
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

    private static long numericField(final byte[] message, final int field) throws IOException {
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

    private static List<byte[]> messages(final byte[] body, final int field) throws IOException {
        final var values = new ArrayList<byte[]>();
        final var input = CodedInputStream.newInstance(body);
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == (field << 3 | 2)) {
                values.add(input.readByteArray());
            } else {
                SabrWire.skip(input, tag);
            }
        }
        return values;
    }

    @Test
    public void videoReportsOnlyFinishedAudioFromTheSameOpenPosition() throws IOException {
        final var audioScript = new Script(join(initial(1), timedSegment(1, 0, 69892)));
        final var sound = source(audioScript);
        final var videoScript = new Script(bytes(1), bytes(1), bytes(1), bytes(1));
        final var picture = new SabrDataSource(ENDPOINT,
                new SabrTrack("v", 298, 7, "variant", false, 1, "x"),
                bytes(5), bytes(6), videoScript);
        final var log = new SabrLog(null, false);
        picture.attachLog(log);
        final var state = new SabrAttestationState();
        final var pair = sound.pairedBuffers(picture);
        final var audio = sound.forPlayback(120000, null, state, () -> 0L, pair);
        final var video = picture.forPlayback(120000, null, state, () -> 0L, pair);
        audio.open(spec());
        video.open(spec());
        video.close();
        assertTrue(messages(videoScript.body(0), 3).isEmpty());
        assertEquals(298, numericField(messageField(audioScript.body(0), 17), 1));
        assertEquals(7, numericField(messageField(audioScript.body(0), 17), 2));
        assertArrayEquals(bytes(11, 1), drain(audio));
        video.open(spec());
        video.close();
        final byte[] body = videoScript.body(1);
        assertEquals(2, numericField(messageField(body, 1), 40));
        assertEquals(42, numericField(messageField(body, 16), 1));
        assertEquals(298, numericField(messageField(body, 17), 1));
        assertEquals(1, messages(body, 2).size());
        assertEquals(42, numericField(messageField(body, 2), 1));
        assertEquals(1, messages(body, 3).size());
        final byte[] range = messageField(body, 3);
        assertEquals(42, numericField(messageField(range, 1), 1));
        assertEquals(69892, numericField(range, 3));
        assertTrue(log.snapshot().contains("peerItag=42 peerEndMs=69892 peerLastSegment=1"));
        video.open(spec().subrange(5000));
        video.close();
        assertTrue(messages(videoScript.body(2), 3).isEmpty());
        audio.cancel();
        video.open(spec());
        video.close();
        audio.close();
        assertTrue(messages(videoScript.body(3), 2).isEmpty());
        assertTrue(messages(videoScript.body(3), 3).isEmpty());
        assertEquals(42, numericField(messageField(videoScript.body(3), 16), 1));
    }

    @Test
    public void audioSendsTwoDistinctRangesWithoutChangingTheRequestedTrack() throws IOException {
        final var soundScript = new Script(join(initial(2), segment(1, 0, 12)), segment(2, 10, 13));
        final var sound = source(soundScript);
        final var videoScript = new Script(bytes(42, 9, 10, 1, 'v', 18, 2, 8, 43, 32, 1,
                20, 11, 8, 1, 18, 1, 'v', 24, 43, 64, 1, 112, 1, 21, 2, 1, 11, 22, 1, 1,
                20, 15, 8, 2, 18, 1, 'v', 24, 43, 72, 1, 88, 0, 96, 17, 112, 1,
                21, 2, 2, 12, 22, 1, 2));
        final var picture = new SabrDataSource(ENDPOINT,
                new SabrTrack("v", 43, 0, "", false, 1, "x"), bytes(5), bytes(6), videoScript);
        final var state = new SabrAttestationState();
        final var pair = sound.pairedBuffers(picture);
        final var audio = sound.forPlayback(20, null, state, () -> 5L, pair);
        final var video = picture.forPlayback(20, null, state, () -> 5L, pair);
        video.open(spec());
        assertArrayEquals(bytes(11, 12), drain(video));
        audio.open(spec());
        assertArrayEquals(bytes(11, 12, 13), drain(audio));
        audio.close();
        video.close();
        final byte[] body = soundScript.body(1);
        assertEquals(1, numericField(messageField(body, 1), 40));
        assertEquals(2, messages(body, 2).size());
        final var ranges = messages(body, 3);
        assertEquals(2, ranges.size());
        assertEquals(42, numericField(messageField(ranges.get(0), 1), 1));
        assertEquals(10, numericField(ranges.get(0), 3));
        assertEquals(43, numericField(messageField(ranges.get(1), 1), 1));
        assertEquals(17, numericField(ranges.get(1), 3));
    }

    @Test
    public void ignoresExpiredAndSupersededPeerRanges() throws IOException {
        final var picture = new SabrTrack("v", 43, 0, "", false, 1, "x");
        final var pair = new SabrTrackBuffers(AUDIO, picture);
        final var audio = pair.open(AUDIO, 0);
        final var video = pair.open(picture, 0);
        final var session = new SabrSession(AUDIO);
        session.metadata(bytes(10, 1, 'v', 18, 2, 8, 42, 32, 1));
        session.start(SabrWire.header(bytes(8, 1, 18, 1, 'v', 24, 42, 64, 1, 112, 1)));
        session.finish();
        session.start(SabrWire.header(bytes(8, 2, 18, 1, 'v', 24, 42, 72, 1,
                88, 0, 96, 10, 112, 1)));
        session.finish();
        audio.publish(session);
        assertEquals(10, video.peer(9).endMs);
        assertEquals(0, video.peer(10).endMs);
        final var next = pair.open(AUDIO, 0);
        audio.publish(session);
        assertEquals(0, video.peer(0).endMs);
        next.publish(session);
        audio.close();
        assertEquals(10, video.peer(0).endMs);
        next.close();
        assertEquals(0, video.peer(0).endMs);
    }

    @Test
    public void reportsOnePlayheadWithDifferentAudioAndVideoBufferEnds() throws IOException {
        final var position = new SabrPlayhead();
        final var loader = position.createCompositeSequenceableLoader();
        loader.reevaluateBuffer(6123000);
        for (final boolean audio : new boolean[]{true, false}) {
            final long end = audio ? 59907 : 62095;
            final var script = new Script(join(initial(2), timedSegment(1, 0, end)),
                    timedSegment(2, end, 10000));
            final var track = new SabrTrack("v", 42, 0, "", audio, 1, "x");
            final var source = new SabrDataSource(ENDPOINT, track, bytes(5), bytes(6), script)
                    .forPlayback(end + 10000, null, new SabrAttestationState(), position);
            source.open(spec());
            assertArrayEquals(bytes(11, 1, 2), drain(source));
            source.close();
            assertEquals(0, numericField(messageField(script.body(0), 1), 28));
            assertEquals(6123, numericField(messageField(script.body(1), 1), 28));
            assertEquals(end, numericField(messageField(script.body(1), 3), 3));
        }
    }

    @Test
    public void readaheadStopsUntilProgressOrCancellationWithoutHoldingTheResponse()
            throws Exception {
        for (final boolean cancel : new boolean[]{false, true}) {
            final var script = new Script(join(bytes(35, 7, 8, 152, 117, 24, 224, 212, 3),
                    initial(2), timedSegment(1, 0, 20000)), timedSegment(2, 20000, 10000));
            final var position = new AtomicLong();
            final var sampled = new CountDownLatch(3);
            final var source = source(script).forPlayback(30000, null,
                    new SabrAttestationState(), () -> {
                        sampled.countDown();
                        return position.get();
                    });
            final var executor = Executors.newSingleThreadExecutor();
            try {
                source.open(spec());
                final var pending = executor.submit(() -> {
                    if (cancel) {
                        assertThrows(InterruptedIOException.class, () -> drain(source));
                    } else {
                        assertArrayEquals(bytes(11, 1, 2), drain(source));
                    }
                    return null;
                });
                assertTrue(sampled.await(5, TimeUnit.SECONDS));
                assertEquals(1, script.requests.size());
                if (cancel) {
                    source.cancel();
                } else {
                    position.set(5500);
                }
                pending.get(5, TimeUnit.SECONDS);
                assertEquals(cancel ? 1 : 2, script.requests.size());
                if (!cancel) {
                    assertEquals(5500, numericField(messageField(script.body(1), 1), 28));
                }
            } finally {
                source.cancel();
                executor.shutdownNow();
                source.close();
            }
        }
    }

    private static byte[] redirect(final String target) throws IOException {
        final var data = new ByteArrayOutputStream();
        final var proto = CodedOutputStream.newInstance(data);
        proto.writeString(1, target);
        proto.flush();
        final int length = data.size();
        assertTrue(length < 16384);
        final byte[] prefix = length < 128 ? bytes(43, length)
                : bytes(43, 128 | (length & 63), length >> 6);
        return join(prefix, data.toByteArray());
    }

    @Test
    public void followsAudioRedirectAfterControlWaitWithoutResettingSession() throws IOException {
        final String next = "https://r2.googlevideo.com/videoplayback?sig=private"
                + "x".repeat(941);
        final byte[] route = redirect(next + "&rn=99");
        final byte[] controls = bytes(57, 12, 8, 13, 16, 1, 26, 2, 77, 78, 32, 1, 40, 2,
                67, 2, 8, 1, 35, 5, 32, 1, 58, 1, 55);
        // Same part order as the API 37 report. Only synthetic identifiers and policy data.
        final var script = new Script(controls,
                join(bytes(47, 0, 58, 2, 8, 2, 52, 2, 8, 1, 53, 2, 8, 1,
                        35, 6, 8, 152, 117, 58, 1, 56), route),
                join(initial(2), segment(1, 0, 12)),
                join(bytes(58, 2, 8, 1), segment(2, 10, 13)),
                join(initial(1), segment(1, 0, 14)));
        final var log = new SabrLog(null, true);
        final String web = "https://www.youtube.com";
        final var template = source(script);
        template.attachDeliveryHeaders(Map.of("Origin", List.of(web), "Referer", List.of(web),
                "Cookie", List.of("private"), "Authorization", List.of("secret")));
        final var source = template.forPlayback(120000);
        source.attachLog(log);
        source.open(spec());
        assertArrayEquals(bytes(11, 12, 13), drain(source));
        assertEquals(4, script.requests.size());
        for (final var request : script.requests) {
            assertEquals(List.of(web), request.headers("Origin"));
            assertEquals(List.of(web), request.headers("Referer"));
            assertNull(request.header("Cookie"));
            assertNull(request.header("Authorization"));
        }
        assertEquals(ENDPOINT + "&rn=1", script.requests.get(1).url().toString());
        assertEquals(next + "&rn=2", script.requests.get(2).url().toString());
        assertEquals(next + "&rn=3", script.requests.get(3).url().toString());
        final byte[] context = messageField(script.body(2), 19);
        assertArrayEquals(bytes(56), messageField(context, 3));
        assertArrayEquals(bytes(8, 13, 18, 2, 77, 78), messageField(context, 5));
        source.close();
        assertTrue(log.snapshot().contains("outcome=REDIRECT "));
        assertTrue(log.snapshot().contains("outcome=COMPLETE_PENDING"));
        assertFalse(log.snapshot().contains("private"));
        assertFalse(log.snapshot().contains("googlevideo"));
        source.open(spec());
        assertArrayEquals(bytes(11, 14), drain(source));
        assertEquals(ENDPOINT + "&rn=0", script.requests.get(4).url().toString());
        source.close();
    }

    @Test
    public void preservesVideoMetadataAcrossRedirectAndReadsTheNextResponse() throws IOException {
        final String next = "https://r2.googlevideo.com/videoplayback?sig=private";
        // API 37 b49a1: 47, 58, 52, 53, 35, 43, 42. The log stops at part 42.
        // No repeated format information on the next host for synthetic video itag 298.
        final byte[] policy = bytes(47, 0, 58, 2, 8, 2, 52, 0, 53, 0,
                35, 6, 16, 152, 117, 58, 1, 56);
        final byte[] metadata = bytes(42, 10, 10, 1, 'v', 18, 3, 8, 170, 2, 32, 1);
        final byte[] media = bytes(
                20, 12, 8, 1, 18, 1, 'v', 24, 170, 2, 64, 1, 112, 1,
                21, 2, 1, 11, 22, 1, 1,
                20, 16, 8, 2, 18, 1, 'v', 24, 170, 2, 72, 1, 88, 0, 96, 10, 112, 1,
                21, 2, 2, 12, 22, 1, 2);
        final var script = new Script(bytes(35, 2, 32, 1),
                join(policy, redirect(next), metadata), media);
        final var source = new SabrDataSource(ENDPOINT,
                new SabrTrack("v", 298, 0, "", false, 1, "x"), bytes(5), bytes(6), script);
        final var log = new SabrLog(null, true);
        source.attachLog(log);
        source.open(spec());
        assertArrayEquals(bytes(11, 12), drain(source));
        source.close();
        assertEquals(3, script.requests.size());
        assertEquals(next + "&rn=2", script.requests.get(2).url().toString());
        assertArrayEquals(bytes(56), messageField(messageField(script.body(2), 19), 3));
        assertTrue(log.snapshot().contains("outcome=REDIRECT parts=7"));
        assertTrue(log.snapshot().contains("outcome=COMPLETE_PENDING"));
        assertFalse(log.snapshot().contains("private"));
    }

    @Test
    public void redirectsOnlyAfterConsumingAndReportingCompleteMedia() throws IOException {
        final String next = ENDPOINT + "&route=other";
        final byte[] route = redirect(next);
        final byte[] other = bytes(20, 7, 8, 3, 18, 1, 'v', 24, 43,
                21, 2, 3, 99, 22, 1, 3);
        final byte[] media = join(initial(2), other, segment(1, 0, 12));
        for (final byte[] response : new byte[][]{join(route, media), join(media, route)}) {
            final var script = new Script(response, segment(2, 10, 13));
            final var source = source(script);
            source.open(spec());
            final byte[] data = new byte[2];
            assertEquals(1, source.read(data, 0, 1));
            assertEquals(1, source.read(data, 1, 1));
            assertArrayEquals(bytes(11, 12), data);
            assertEquals(1, script.requests.size());
            assertArrayEquals(bytes(13), drain(source));
            source.close();
            assertEquals(next + "&rn=1", script.requests.get(1).url().toString());
            final byte[] range = messageField(script.body(1), 3);
            assertEquals(10, numericField(range, 3));
            assertEquals(1, numericField(range, 5));
        }
    }

    @Test
    public void avoidsAnotherRequestWhenRedirectAccompaniesTheFinalSegment() throws IOException {
        final var script = new Script(join(redirect(ENDPOINT + "&route=other"),
                initial(1), segment(1, 0, 12)));
        final var source = source(script);
        source.open(spec());
        assertArrayEquals(bytes(11, 12), drain(source));
        assertEquals(1, script.requests.size());
        source.close();
    }

    @Test
    public void refusesRedirectWithUnfinishedSelectedOrInterleavedTrack() throws IOException {
        final byte[] route = redirect(ENDPOINT + "&route=other");
        final byte[] open = bytes(20, 15, 8, 2, 18, 1, 'v', 24, 42, 72, 1,
                88, 0, 96, 10, 112, 1, 21, 2, 2, 12);
        final byte[] other = bytes(20, 7, 8, 3, 18, 1, 'v', 24, 43);
        for (final byte[] unfinished : new byte[][]{open, other}) {
            final var script = new Script(join(route, initial(2), unfinished));
            final var source = source(script);
            final var log = new SabrLog(null, true);
            source.attachLog(log);
            source.open(spec());
            assertThrows(SabrDataSource.ControlFailure.class, () -> drain(source));
            assertTrue(log.snapshot().contains("redirectReason=INCOMPLETE_TRACK"));
            assertEquals(1, script.requests.size());
        }
    }

    @Test
    public void refusalAfterRedirectAndMediaStillStopsTheSession() throws IOException {
        final var script = new Script(join(redirect(ENDPOINT + "&route=other"),
                initial(2), segment(1, 0, 12), bytes(58, 2, 8, 3)));
        final var source = source(script);
        source.open(spec());
        assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(source)).isAttestationRequired());
        assertEquals(1, script.requests.size());
    }

    @Test
    public void rejectsConflictingFormatBeforeSwitchingHost() throws IOException {
        final var script = new Script(join(initial(2), redirect(ENDPOINT + "&route=other"),
                bytes(42, 9, 10, 1, 'v', 18, 2, 8, 42, 32, 3)));
        final var source = source(script);
        source.open(spec());
        assertThrows(IOException.class, () -> drain(source));
        assertEquals(1, script.requests.size());
    }

    @Test
    public void refusesInvalidRedirectsBeforeTheNextCall() throws IOException {
        for (final String target : new String[]{"", "http://r1.googlevideo.com/videoplayback",
                "https://r1.googlevideo.com.example.org/videoplayback",
                "https://r1.googlevideo.com:8443/videoplayback",
                "https://user@r1.googlevideo.com/videoplayback",
                "https://r1.googlevideo.com/path", ENDPOINT + "#secret", ENDPOINT + "&pot=secret",
                ENDPOINT + "&expire=1", ENDPOINT + "&expire=1&expire=2", ENDPOINT + "&rn=2"}) {
            final var script = new Script(redirect(target));
            final var log = new SabrLog(null, true);
            final var source = source(script);
            source.attachLog(log);
            source.open(spec());
            final var error = assertThrows(SabrDataSource.ControlFailure.class,
                    () -> drain(source));
            assertFalse(error.isOpeningOf(log));
            assertTrue(log.snapshot().contains("outcome=REDIRECT_REJECTED"));
            assertTrue(log.snapshot().contains("redirectReason="));
            assertFalse(log.snapshot().contains("secret"));
            assertEquals(1, script.requests.size());
        }
    }

    @Test
    public void rejectsAmbiguousAndTruncatedRedirectResponses() throws IOException {
        final byte[] route = redirect(ENDPOINT + "&other=1");
        for (final byte[] response : new byte[][]{join(route, route),
                join(route, bytes(85, 0)), join(route, bytes(58)),
                bytes(43, 6, 10, 1, 'a', 10, 1, 'b'), bytes(43, 5, 10, 3, 'a')}) {
            final var script = new Script(response);
            final var source = source(script);
            source.open(spec());
            assertThrows(IOException.class, () -> drain(source));
            assertEquals(1, script.requests.size());
        }
    }

    @Test
    public void refusesRedirectLoopsAndBoundsDistinctDestinations() throws IOException {
        final byte[] a = redirect(ENDPOINT + "&route=a");
        final byte[] b = redirect(ENDPOINT + "&route=b");
        final byte[] c = redirect(ENDPOINT + "&route=c");
        final byte[] d = redirect(ENDPOINT + "&route=d");
        for (final byte[][] chain : new byte[][][]{{a, b, a}, {a, b, c, d}}) {
            final var script = new Script(chain);
            final var source = source(script);
            source.open(spec());
            assertThrows(SabrDataSource.ControlFailure.class, () -> drain(source));
            assertEquals(chain.length, script.requests.size());
        }
    }

    @Test
    public void redirectedDenialDoesNotRetryOrAllowFallback() throws IOException {
        final var script = new Script(redirect(ENDPOINT + "&route=other"), null);
        final var source = source(script);
        final var log = new SabrLog(null, true);
        source.attachLog(log);
        source.open(spec());
        final var denied = assertThrows(SabrDataSource.ForbiddenException.class,
                () -> drain(source));
        assertFalse(denied.isOpeningOf(log));
        assertEquals(2, script.requests.size());
    }

    @Test
    public void trailingRefusalStopsRedirectAndSubsequentOpens() throws IOException {
        final var script = new Script(join(redirect(ENDPOINT + "&other=1"),
                bytes(58, 4, 8, 3, 16, 10)));
        final var source = source(script);
        source.open(spec());
        assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(source)).isAttestationRequired());
        assertThrows(SabrDataSource.ProtectionFailure.class, () -> source.open(spec()));
        assertEquals(1, script.requests.size());
    }

    @Test
    public void obeysControlWaitAndRetainsOpaqueSessionContext() throws IOException {
        final byte[] controls = bytes(
                57, 12, 8, 13, 16, 1, 26, 2, 77, 78, 32, 1, 40, 2,
                67, 2, 8, 7, 35, 5, 32, 20, 58, 1, 55);
        final var script = new Script(controls, join(initial(1), segment(1, 0, 12)));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final long start = System.nanoTime();
        assertArrayEquals(bytes(11, 12), drain(source));
        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(20));
        assertEquals(2, script.requests.size());
        assertEquals(ENDPOINT + "&rn=1", script.requests.get(1).url().toString());
        final byte[] context = messageField(script.body(1), 19);
        assertArrayEquals(bytes(55), messageField(context, 3));
        assertArrayEquals(bytes(8, 13, 18, 2, 77, 78), messageField(context, 5));
        source.close();
        assertTrue(log.snapshot().contains("outcome=CONTROL_WAIT"));
        assertTrue(log.snapshot().contains("SESSION_DELAY_MS 20"));
        assertTrue(log.snapshot().contains("outcome=COMPLETE"));
    }

    @Test
    public void limitsControlOnlyResponsesWithoutStartupFallback() throws IOException {
        final byte[] wait = bytes(35, 2, 32, 1);
        final var script = new Script(wait, wait, wait, wait);
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.ControlFailure.class,
                () -> drain(source));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(4, script.requests.size());
        assertNull(source.getUri());
        assertTrue(log.snapshot().contains("outcome=CONTROL_ERROR"));
    }

    @Test
    public void rejectsUnsupportedControlRatherThanReplaying() throws IOException {
        final var script = new Script(bytes(59, 0, 35, 2, 32, 1));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.ControlFailure.class,
                () -> drain(source));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(1, script.requests.size());
        assertTrue(log.snapshot().contains("outcome=CONTROL_ERROR"));
    }

    @Test
    public void reportsProtectionStatusAfterWaitWithoutRetryOrFallback() throws IOException {
        for (final int status : new int[]{0, 3, 99}) {
            final var script = new Script(bytes(35, 2, 32, 1),
                    join(bytes(47, 13, 26, 9, 'p', 'r', 'i', 'v', 'a', 't', 'e', 'i', 'd', 32, 12,
                                    58, 4, 8, status, 16, 0),
                            initial(1), segment(1, 0, 12)));
            final var log = new SabrLog(null, true);
            final var source = source(script);
            source.attachLog(log);
            source.open(spec());
            final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> drain(source));
            assertSame(failure, SabrDataSource.ResponseFailure.find(new IOException(failure)));
            assertFalse(failure.isOpeningOf(log));
            assertFalse(failure.alreadyRecovered());
            assertEquals(2, script.requests.size());
            assertNull(source.getUri());
            final String report = log.snapshot();
            assertTrue(report.contains("outcome=CONTROL_WAIT"));
            assertEquals(status == 3, failure.isAttestationRequired());
            assertTrue(report.contains(status == 3 ? "outcome=ATTESTATION_REQUIRED"
                    : "outcome=PROTECTION_UNCONFIRMED"));
            assertTrue(report.contains("PLAYBACK_START(startPolicyPresent=false"));
            assertTrue(report.contains("videoIdPresent=true startTimeoutMs=12"));
            assertTrue(report.contains("STREAM_PROTECTION(status=" + status + " maxRetries=0)"));
            assertFalse(report.contains("privateid"));
            assertFalse(report.contains("FIRST_BYTES"));
        }
    }

    @Test
    public void processesOnlyMediaSuppliedInPendingResponseAndStopsOnRequired()
            throws IOException {
        final var script = new Script(bytes(35, 2, 32, 1),
                join(bytes(58, 2, 8, 2), initial(2), segment(1, 0, 12)),
                join(bytes(58, 4, 8, 3, 16, 10), segment(2, 10, 99)));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final byte[] data = new byte[1];
        assertEquals(1, source.read(data, 0, 1));
        assertEquals(11, data[0]);
        assertEquals(1, source.read(data, 0, 1));
        assertEquals(12, data[0]);
        final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> source.read(data, 0, 1));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(12, data[0]);
        assertEquals(3, script.requests.size());
        assertNull(source.getUri());
        final String report = log.snapshot();
        assertTrue(report.contains("outcome=COMPLETE_PENDING"));
        assertTrue(report.contains("STREAM_PROTECTION(status=2 maxRetries=absent)"));
        assertTrue(failure.isAttestationRequired());
        assertTrue(report.contains("outcome=ATTESTATION_REQUIRED"));
        assertTrue(report.contains("STREAM_PROTECTION(status=3 maxRetries=10)"));
    }

    @Test
    public void explicitAttestationRequirementBlocksSiblingAndReopenedLoaders()
            throws IOException {
        final var audioScript = new Script(join(bytes(58, 2, 8, 2),
                initial(2), segment(1, 0, 12)));
        final var videoScript = new Script(bytes(58, 4, 8, 3, 16, 10));
        final var state = new SabrAttestationState();
        final var audioTemplate = source(audioScript);
        final var videoTemplate = new SabrDataSource(ENDPOINT,
                new SabrTrack("v", 43, 0, "", false, 1, "x"),
                bytes(5), bytes(6), videoScript);
        final var log = new SabrLog(null, false);
        audioTemplate.attachLog(log);
        videoTemplate.attachLog(log);
        final var audio = audioTemplate.forPlayback(20, null, state);
        final var video = videoTemplate.forPlayback(20, null, state);
        audio.open(spec());
        video.open(spec());
        assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(video)).isAttestationRequired());

        // The audio response had already been admitted before the video's refusal.
        final byte[] data = new byte[2];
        assertEquals(1, audio.read(data, 0, 1));
        assertEquals(1, audio.read(data, 1, 1));
        assertArrayEquals(bytes(11, 12), data);
        final var blocked = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(audio));
        assertTrue(blocked.isAttestationRequired());
        assertFalse(blocked.isOpeningOf(log));

        // Closing or recreating a loader for the same source must not clear the requirement.
        assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> audio.open(spec())).isAttestationRequired());
        assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> videoTemplate.forPlayback(20, null, state).open(spec().subrange(10)))
                .isAttestationRequired());
        assertEquals(1, audioScript.requests.size());
        assertEquals(1, videoScript.requests.size());
        assertTrue(log.snapshot().contains("audio ATTESTATION_BLOCKED"));

        // The gate is local to this source, not a global ban on other sessions.
        final var independent = source(new Script(join(initial(1), segment(1, 0, 15))));
        independent.open(spec());
        assertArrayEquals(bytes(11, 15), drain(independent));
        independent.close();
    }

    @Test
    public void attestationRequirementBlocksRenewalAndRejectsLateReplacement()
            throws IOException {
        for (final boolean requiredBeforeRenewal : new boolean[]{true, false}) {
            final AtomicLong clock = new AtomicLong(100000);
            final var state = new SabrAttestationState();
            final var before = new Script();
            final var after = new Script();
            final var original = versioned(before, 7, 100, clock);
            final AtomicInteger attempts = new AtomicInteger();
            final var renewal = new SabrRenewal(new SabrRenewal.Tracks(original, null), () -> {
                attempts.incrementAndGet();
                state.requireAttestation();
                return new SabrRenewal.Tracks(versioned(after, 7, 110, clock), null);
            });
            if (requiredBeforeRenewal) {
                state.requireAttestation();
            }
            final var loader = original.forPlayback(20, renewal, state);
            final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> loader.open(spec()));
            assertTrue(failure.isAttestationRequired());
            assertEquals(requiredBeforeRenewal ? 0 : 1, attempts.get());
            assertTrue(before.requests.isEmpty());
            assertTrue(after.requests.isEmpty());
            assertNull(loader.getUri());
        }
    }

    @Test
    public void alreadyAdmittedStartupFailureCannotOfferFallbackAfterSiblingRequirement()
            throws IOException {
        final var state = new SabrAttestationState();
        final Call call = mock(Call.class);
        final var source = source(request -> {
            try {
                when(call.execute()).thenAnswer(invocation -> {
                    state.requireAttestation();
                    return response(request, 403, UMP);
                });
            } catch (final IOException error) {
                throw new AssertionError(error);
            }
            return call;
        });
        final var log = new SabrLog(null, true);
        source.attachLog(log);
        final var loader = source.forPlayback(20, null, state);
        final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> loader.open(spec()));
        assertTrue(failure.isAttestationRequired());
        assertFalse(failure.isOpeningOf(log));
        verify(call).execute();

        final var secondState = new SabrAttestationState();
        final var script = new Script(bytes(35, 0));
        final var template = source(script);
        template.attachLog(log);
        final var second = template.forPlayback(20, null, secondState);
        second.open(spec());
        secondState.requireAttestation();
        final var incomplete = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(second));
        assertTrue(incomplete.isAttestationRequired());
        assertFalse(incomplete.isOpeningOf(log));
        assertEquals(1, script.requests.size());
    }

    @Test
    public void pendingTimeoutCannotBecomeAnAutomaticPlayerReload() throws IOException {
        final var script = new Script(join(bytes(58, 2, 8, 2), initial(2), segment(1, 0, 12)));
        final var timeout = new SocketTimeoutException("fixture");
        final var stalled = mock(Call.class);
        when(stalled.execute()).thenThrow(timeout);
        final var loader = source(request -> script.requests.isEmpty()
                ? script.newCall(request) : stalled);
        loader.open(spec());
        final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(loader));
        assertFalse(failure.isAttestationRequired());
        assertSame(timeout, failure.getCause());
        assertSame(failure, SabrDataSource.ResponseFailure.find(new IOException(failure)));
        assertNull(loader.getUri());
        verify(stalled).execute();
    }

    @Test
    public void siblingRequirementSurvivesTransportFailureDuringOpenAndRead() throws IOException {
        for (final boolean duringOpen : new boolean[]{true, false}) {
            final var state = new SabrAttestationState();
            final var error = new IOException("fixture");
            final var failing = mock(Call.class);
            when(failing.execute()).thenAnswer(invocation -> {
                state.requireAttestation();
                throw error;
            });
            final var script = new Script(join(initial(2), segment(1, 0, 12)));
            final var template = source(request -> duringOpen || !script.requests.isEmpty()
                    ? failing : script.newCall(request));
            final var loader = template.forPlayback(20, null, state);
            final var failure = assertThrows(SabrDataSource.ProtectionFailure.class, () -> {
                loader.open(spec());
                drain(loader);
            });
            assertTrue(failure.isAttestationRequired());
            assertSame(error, failure.getCause());
            assertEquals(duringOpen ? 0 : 1, script.requests.size());
            assertNull(loader.getUri());
            verify(failing).execute();
        }
    }

    @Test
    public void ordinaryTimeoutAndExplicitCancellationRetainTheirOriginalErrors()
            throws IOException {
        final var timeout = new SocketTimeoutException("fixture");
        final var stalled = mock(Call.class);
        when(stalled.execute()).thenThrow(timeout);
        final var normal = source(request -> stalled);
        assertSame(timeout, assertThrows(SocketTimeoutException.class, () -> normal.open(spec())));

        final var script = new Script(join(bytes(58, 2, 8, 2), initial(2), segment(1, 0, 12)));
        final var pending = source(script);
        pending.open(spec());
        final var data = new byte[1];
        assertEquals(1, pending.read(data, 0, 1));
        pending.cancel();
        assertThrows(InterruptedIOException.class, () -> drain(pending));
        assertEquals(1, script.requests.size());
        assertNull(pending.getUri());
    }

    // b53a1 received a fresh NEXT_REQUEST_POLICY at about 15 s buffered. Only
    // the video response carried other (251) media. No real session data is used.
    private static byte[] policyOnly(final boolean audio) {
        final byte[] controls = bytes(47, 0, 58, 2, 8, 2, 52, 0, 53, 0,
                35, 13, 8, 152, 117, 16, 152, 117, 24, 224, 212, 3, 58, 1, 56);
        if (audio) {
            return controls;
        }
        final byte[] other = bytes(20, 8, 8, 3, 18, 1, 'v', 24, 251, 1,
                21, 2, 3, 99, 22, 1, 3);
        return join(controls, other, other, other);
    }

    @Test
    public void continuesAtAdvancedPlayheadWithTheSameCompletedRange() throws IOException {
        for (final boolean audio : new boolean[]{true, false}) {
            final long end = audio ? 69892 : 60233;
            final long position = audio ? 54921 : 45235;
            final var script = new Script(join(initial(2), timedSegment(1, 0, end)),
                    policyOnly(audio), join(bytes(58, 2, 8, 1), timedSegment(2, end, 6000)));
            final var track = new SabrTrack("v", 42, 0, "", audio, 1, "x");
            final var log = new SabrLog(null, audio);
            final var template = new SabrDataSource(ENDPOINT, track, bytes(5), bytes(6), script);
            template.attachLog(log);
            final var loader = template.forPlayback(end + 6000, null,
                    new SabrAttestationState(),
                    () -> script.requests.size() < 2 ? position : end - 5000);
            loader.open(spec());
            assertArrayEquals(bytes(11, 1, 2), drain(loader));
            loader.close();
            assertEquals(3, script.requests.size());
            assertEquals(ENDPOINT + "&rn=2", script.requests.get(2).url().toString());
            assertEquals(position, numericField(messageField(script.body(1), 1), 28));
            assertEquals(end - 5000, numericField(messageField(script.body(2), 1), 28));
            assertArrayEquals(messageField(script.body(1), 3), messageField(script.body(2), 3));
            assertArrayEquals(bytes(56), messageField(messageField(script.body(2), 19), 3));
            assertTrue(log.snapshot().contains("outcome=POLICY_WAIT"));
            assertEquals(0, log.fallback());
        }
    }

    @Test
    public void b56ControlOnlyGapsWaitForTheReserveAndStopOnTheSecondGap()
            throws IOException {
        for (final boolean audio : new boolean[]{true, false}) {
            final long end = audio ? 69892 : 60875;
            final long position = audio ? 54896 : 45889;
            final long resume = audio ? 64892 : 55875;
            // Both tracks received only controls, including status 2 and a 15 s target.
            final var script = new Script(join(initial(2), timedSegment(1, 0, end)),
                    policyOnly(true), policyOnly(true));
            final var track = new SabrTrack("v", 42, 0, "", audio, 1, "x");
            final var template = new SabrDataSource(ENDPOINT, track, bytes(5), bytes(6), script);
            final var log = new SabrLog(null, audio);
            template.attachLog(log);
            final var samples = new AtomicInteger();
            final var loader = template.forPlayback(120000, null, new SabrAttestationState(),
                    () -> {
                        if (script.requests.size() < 2) {
                            return position;
                        }
                        return samples.getAndIncrement() == 0 ? position + 2000 : resume;
                    });
            loader.open(spec());
            final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> drain(loader));
            assertFalse(failure.isAttestationRequired());
            assertEquals(3, script.requests.size());
            assertEquals(resume, numericField(messageField(script.body(2), 1), 28));
            assertArrayEquals(messageField(script.body(1), 3), messageField(script.body(2), 3));
            assertTrue(log.snapshot().contains("POLICY_RESUME_AT_MS " + resume));
            assertTrue(log.snapshot().contains("outcome=PROTECTION_PENDING_NO_COMPLETE_MEDIA"));
            assertEquals(0, log.fallback());
        }
    }

    @Test
    public void stopsOnRepeatedEmptyPolicyOrExplicitRefusal() throws IOException {
        for (final boolean required : new boolean[]{true, false}) {
            final var script = new Script(join(initial(2), timedSegment(1, 0, 60233)),
                    policyOnly(true), required ? bytes(58, 2, 8, 3) : policyOnly(true));
            final var loader = source(script).forPlayback(80000, null,
                    new SabrAttestationState(),
                    () -> script.requests.size() < 2 ? 45235 : 55233);
            loader.open(spec());
            final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> drain(loader));
            assertEquals(required, failure.isAttestationRequired());
            assertEquals(3, script.requests.size());
        }
    }

    @Test
    public void policyWaitCannotStartFromMissingControlsOrIncompleteMedia() throws IOException {
        final byte[] pending = bytes(58, 2, 8, 2);
        for (final byte[] response : new byte[][]{
                pending, join(pending, bytes(35, 7, 8, 152, 117, 24, 224, 212, 3)),
                join(pending, bytes(35, 6, 8, 152, 117, 58, 1, 56)),
                join(policyOnly(true), bytes(20, 7, 8, 3, 18, 1, 'v', 24, 43)),
                join(policyOnly(true), bytes(85, 0)), join(policyOnly(true), bytes(58, 2, 8, 2)),
                join(policyOnly(true), bytes(35, 0))}) {
            final var script = new Script(join(initial(2), timedSegment(1, 0, 60233)), response);
            final var loader = source(script).forPlayback(80000, null,
                    new SabrAttestationState(), () -> 45235);
            loader.open(spec());
            assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(loader));
            assertEquals(2, script.requests.size());
        }
    }

    @Test
    public void noPolicyContinuationOnStartupOrWithAnExhaustedBuffer() throws IOException {
        for (final boolean startup : new boolean[]{true, false}) {
            final var script = startup ? new Script(policyOnly(true))
                    : new Script(join(initial(2), timedSegment(1, 0, 60233)), policyOnly(true));
            final var loader = source(script).forPlayback(80000, null,
                    new SabrAttestationState(), () -> 60000);
            loader.open(spec());
            assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(loader));
            assertEquals(startup ? 1 : 2, script.requests.size());
        }
    }

    @Test
    public void stalledPlayheadDoesNotResendAfterThePolicyDeadline() throws IOException {
        // A 1 ms maximum interval makes the deadline deterministic without a long sleep.
        final var script = new Script(join(initial(2), timedSegment(1, 0, 60233)),
                bytes(58, 2, 8, 2, 35, 8, 8, 152, 117, 24, 1, 58, 1, 56));
        final var log = new SabrLog(null, true);
        final var template = source(script);
        template.attachLog(log);
        final var loader = template.forPlayback(80000, null,
                new SabrAttestationState(), () -> 45235);
        loader.open(spec());
        assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(loader));
        assertEquals(2, script.requests.size());
        assertTrue(log.snapshot().contains("POLICY_STALLED 45235"));
    }

    @Test
    public void pendingResponseWithoutMediaOrServerWaitDoesNotReplay() throws IOException {
        final var script = new Script(bytes(47, 0, 58, 2, 8, 2));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(source));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(1, script.requests.size());
        assertNull(source.getUri());
        assertTrue(log.snapshot().contains("outcome=PROTECTION_PENDING_NO_COMPLETE_MEDIA"));
        assertFalse(log.snapshot().contains("FIRST_BYTES"));
    }

    @Test
    public void b69PendingAudioHonorsExplicitBackoffWithRequestMetadata() throws IOException {
        for (final byte[] metadata : new byte[][]{
                bytes(52, 0), bytes(53, 0), bytes(52, 2, 8, 1, 53, 2, 8, 1)}) {
            final var script = new Script(join(bytes(47, 0, 58, 2, 8, 2), metadata,
                    bytes(35, 12, 8, 152, 117, 24, 224, 212, 3, 32, 1, 58, 1, 56)),
                    join(bytes(58, 2, 8, 1), initial(1), segment(1, 0, 12)));
            final var log = new SabrLog(null, true);
            final var source = source(script);
            source.attachLog(log);
            source.open(spec());
            assertArrayEquals(bytes(11, 12), drain(source));
            source.close();
            assertEquals(2, script.requests.size());
            assertTrue(log.snapshot().contains("outcome=PROTECTION_PENDING_WAIT"));
            assertTrue(log.snapshot().contains("SESSION_DELAY_MS 1"));
        }
    }

    @Test
    public void requestMetadataDoesNotAuthorizeUnknownOrUnprotectedWaits() throws IOException {
        for (final byte[] before : new byte[][]{bytes(47, 0), bytes(58, 2, 8, 2, 99, 0),
                bytes(58, 2, 8, 1)}) {
            final var script = new Script(join(before, bytes(52, 0, 53, 0, 35, 2, 32, 1)));
            final var source = source(script);
            source.open(spec());
            assertThrows(SabrDataSource.ControlFailure.class, () -> drain(source));
            assertEquals(1, script.requests.size());
        }
    }

    @Test
    public void pendingWithExplicitWaitCanBeConfirmedInSameSession() throws IOException {
        final var script = new Script(bytes(47, 0, 58, 2, 8, 2, 35, 2, 32, 1),
                join(bytes(58, 2, 8, 1), initial(1), segment(1, 0, 12)));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        assertArrayEquals(bytes(11, 12), drain(source));
        source.close();
        assertEquals(2, script.requests.size());
        assertTrue(log.snapshot().contains("outcome=PROTECTION_PENDING_WAIT"));
        assertTrue(log.snapshot().contains("SESSION_DELAY_MS 1"));
        assertTrue(log.snapshot().contains("STREAM_PROTECTION(status=1 maxRetries=absent)"));
        assertTrue(log.snapshot().contains("protectionPending=false"));
    }

    @Test
    public void pendingProtectionSurvivesResponseWithoutNewStatus() throws IOException {
        final var script = new Script(join(bytes(58, 2, 8, 2), initial(1)), bytes(35, 0));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(source));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(2, script.requests.size());
        assertTrue(log.snapshot().contains("outcome=PROTECTION_PENDING_NO_COMPLETE_MEDIA"));
        assertTrue(log.snapshot().contains("protection=- protectionPending=true"));
    }

    @Test
    public void pendingProtectionDoesNotRenewExpiredSession() throws IOException {
        final AtomicLong clock = new AtomicLong(99999);
        final var script = new Script(join(bytes(58, 2, 8, 2), versionedStart()));
        final var original = versioned(script, 7, 100, clock);
        final var renewal = new SabrRenewal(new SabrRenewal.Tracks(original, null), () -> {
            throw new AssertionError("Unexpected renewal while protection is pending");
        });
        final var source = original.forPlayback(20, renewal);
        source.open(spec());
        assertEquals(1, source.read(new byte[1], 0, 1));
        assertEquals(1, source.read(new byte[1], 0, 1));
        clock.incrementAndGet();
        assertThrows(SabrDataSource.ProtectionFailure.class, () -> drain(source));
        assertEquals(1, script.requests.size());
        assertNull(source.getUri());
    }

    @Test
    public void protectionFailureOnFirstResponseDoesNotOfferFallback() throws IOException {
        final var script = new Script(bytes(58, 2, 8, 3));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                () -> drain(source));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(1, script.requests.size());
        assertTrue(failure.isAttestationRequired());
        assertTrue(log.snapshot().contains("outcome=ATTESTATION_REQUIRED"));
        assertTrue(log.snapshot().contains("STREAM_PROTECTION(status=3 maxRetries=absent)"));
    }

    @Test
    public void cancellationInterruptsControlWait() throws Exception {
        final var script = new Script(bytes(35, 3, 32, 192, 37));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var executor = Executors.newSingleThreadExecutor();
        try {
            final Future<?> pendingRead = executor.submit(() -> {
                assertThrows(InterruptedIOException.class, () -> drain(source));
            });
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!log.snapshot().contains("SESSION_DELAY_MS 4800")
                    && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertTrue(log.snapshot().contains("SESSION_DELAY_MS 4800"));
            source.cancel();
            pendingRead.get(1, TimeUnit.SECONDS);
            assertEquals(1, script.requests.size());
            assertNull(source.getUri());
        } finally {
            source.cancel();
            executor.shutdownNow();
        }
    }

    @Test
    public void incompleteContinuationIsTerminalRatherThanAStartupFailure() throws IOException {
        final Script script = new Script(initial(1), bytes(35, 0));
        final var log = new SabrLog(null, true);
        final var source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var failure = assertThrows(SabrDataSource.IncompleteTrackException.class,
                () -> drain(source));
        assertFalse(failure.isOpeningOf(log));
        assertEquals(2, script.requests.size());
        assertNull(source.getUri());
        assertTrue(log.snapshot().contains("UMP_RESPONSE rn=0 outcome=COMPLETE"));
        assertTrue(log.snapshot().contains("UMP_RESPONSE rn=1 outcome=NO_SELECTED_HEADER"));
        assertTrue(log.snapshot().contains("lastMediaEndMs=-1 lastMediaCall=0"));
    }

    @Test
    public void isolatesConnectionPoolsAcrossTracksAndReopens() throws IOException {
        final var audio = new SabrDataSource(ENDPOINT, AUDIO, bytes(5), bytes(6));
        final var video = new SabrDataSource(ENDPOINT,
                new SabrTrack("v", 43, 0, "", false, 1, "x"), bytes(5), bytes(6));
        final var first = (OkHttpClient) audio.callsForOpen();
        assertSame(first, audio.callsForOpen());
        assertFalse(first.retryOnConnectionFailure());
        assertFalse(first.followRedirects());
        assertFalse(first.followSslRedirects());
        final var sibling = (OkHttpClient) video.callsForOpen();
        assertNotSame(first.connectionPool(), sibling.connectionPool());
        audio.close();
        assertSame(sibling, video.callsForOpen());
        final var reopened = (OkHttpClient) audio.callsForOpen();
        assertNotSame(first.connectionPool(), reopened.connectionPool());
        audio.close();
        video.close();
    }

    @Test
    public void recordsRealDnsPhaseWithoutResolvingOrPublishingTheHost() throws IOException {
        final var template = new SabrDataSource(ENDPOINT, AUDIO, bytes(5), bytes(6));
        final var lookups = new AtomicInteger();
        final var client = ((OkHttpClient) template.callsForOpen()).newBuilder()
                .proxy(Proxy.NO_PROXY)
                .dns(host -> {
                    lookups.incrementAndGet();
                    throw new UnknownHostException("private " + host);
                }).build();
        final var log = new SabrLog(null, true);
        final var source = source(client);
        source.attachLog(log);
        assertThrows(IOException.class, () -> source.open(spec()));
        assertEquals(1, lookups.get());
        assertTrue(log.snapshot().contains("kind=DNS phase=DNS connectStarted=false"
                + " acquired=false bodySent=false"));
        assertFalse(log.snapshot().contains("private"));
        assertFalse(log.snapshot().contains("googlevideo"));
        template.close();
    }

    @Test
    public void classifiesNestedTransportFailuresWithoutReplayingOrLeakingCauses()
            throws IOException {
        final String secret = "https://private.invalid/?sig=secret";
        final IOException[] causes = {new EOFException(secret), new SocketException(secret),
                new NoRouteToHostException(secret), new ProtocolException(secret),
                new SocketTimeoutException(secret), new IOException(secret)};
        final String[] expected = {"EOF", "SOCKET", "NO_ROUTE", "PROTOCOL", "TIMEOUT", "IO"};
        for (int i = 0; i < causes.length; i++) {
            final var call = mock(Call.class);
            final var wrapped = new IOException(secret, causes[i]);
            when(call.execute()).thenThrow(wrapped);
            final var source = source(request -> call);
            final var log = new SabrLog(null, true);
            source.attachLog(log);
            assertSame(wrapped, assertThrows(IOException.class, () -> source.open(spec())));
            verify(call, times(1)).execute();
            assertTrue(log.snapshot().contains("kind=" + expected[i] + " phase="));
            assertFalse(log.snapshot().contains("secret"));
            assertFalse(log.snapshot().contains("private"));
        }
    }

    @Test
    public void explicitLoaderCancellationIsNotATimeout() throws IOException {
        final var script = new Script(initial(1));
        final var source = source(script);
        final var log = new SabrLog(null, true);
        source.attachLog(log);
        source.open(spec());
        source.cancel();
        assertThrows(InterruptedIOException.class, () -> drain(source));
        assertTrue(log.snapshot().contains("audio BODY_FAILED call=1 kind=CANCELLED"));
    }

    @Test
    public void bodyFailuresAreDistinctFromHeaderFailuresAndRedacted() throws IOException {
        for (final boolean timeout : new boolean[]{true, false}) {
            final Call call = mock(Call.class);
            when(call.isCanceled()).thenReturn(timeout);
            final var problem = new InterruptedIOException(timeout ? "timeout" : "private");
            final var stream = new java.io.InputStream() {
                @Override
                public int read() throws IOException {
                    throw problem;
                }
            };
            final var body = ResponseBody.create(MediaType.get(UMP), -1,
                    okio.Okio.buffer(okio.Okio.source(stream)));
            final var request = new Request.Builder().url(ENDPOINT).build();
            when(call.execute()).thenReturn(response(request, 200, UMP).newBuilder()
                    .body(body).build());
            final var source = source(ignored -> call);
            final var log = new SabrLog(null, true);
            source.attachLog(log);
            source.open(spec());
            assertThrows(InterruptedIOException.class, () -> drain(source));
            final String report = log.snapshot();
            final String kind = timeout ? "TIMEOUT" : "INTERRUPTED";
            assertTrue(report.contains("audio BODY_FAILED call=1 kind=" + kind));
            assertTrue(report.contains("bodyFailures=1 lastBodyFailure=" + kind));
            assertTrue(report.contains("lastHttp=200"));
            assertTrue(report.contains("callFailures=0"));
            assertFalse(report.contains("private"));
        }
    }

    @Test
    public void distinguishesPooledAcquisitionFromConnectionAndBodyProgress() {
        final var call = mock(Call.class);
        final var connection = mock(Connection.class);
        final var reused = new SabrCallTrace();
        reused.connectionAcquired(call, connection);
        assertEquals(" phase=ACQUIRED connectStarted=false acquired=true bodySent=false",
                reused.failureInfo());
        final var fresh = new SabrCallTrace();
        fresh.connectStart(call, new java.net.InetSocketAddress(443), Proxy.NO_PROXY);
        fresh.secureConnectStart(call);
        assertEquals(" phase=TLS connectStarted=true acquired=false bodySent=false",
                fresh.failureInfo());
        fresh.connectionAcquired(call, connection);
        fresh.requestBodyEnd(call, 123);
        fresh.responseHeadersStart(call);
        assertEquals(" phase=RESPONSE_HEADERS connectStarted=true acquired=true bodySent=true",
                fresh.failureInfo());
    }

    @Test
    public void logsOnlyTheCategoryOfANetworkFailure() throws IOException {
        final var call = mock(Call.class);
        when(call.execute()).thenThrow(new java.net.UnknownHostException(
                "https://private.invalid/video?token=do-not-export"));
        final var log = new SabrLog(null, true);
        final var source = source(request -> call);
        source.attachLog(log);
        assertThrows(IOException.class, () -> source.open(spec()));
        final String report = log.snapshot();
        assertTrue(report.contains("audio CALL_FAILED rn=0 waitMs="));
        assertTrue(report.contains("audio SUMMARY calls=1 httpErrors=0 callFailures=1"));
        assertTrue(report.contains("kind=DNS"));
        assertFalse(report.contains("private.invalid"));
        assertFalse(report.contains("token"));
        assertFalse(report.contains("do-not-export"));
        assertFalse(report.contains("UnknownHostException"));
    }

    @Test
    public void stopsOnDeniedContinuationWithoutRetry() throws IOException {
        final Script script = new Script(join(initial(2), segment(1, 0, 12)), null);
        final SabrLog log = new SabrLog(null, true);
        final SabrDataSource source = source(script);
        source.attachLog(log);
        source.open(spec());
        final var denied = assertThrows(SabrDataSource.ForbiddenException.class,
                () -> drain(source));
        assertEquals("SABR HTTP 403", denied.getMessage());
        assertTrue(!denied.isOpeningOf(log));
        assertThrows(IOException.class, () -> drain(source));
        assertNull(source.getUri());
        assertEquals(2, script.requests.size());
        final String report = log.snapshot();
        assertTrue(report.contains("audio HTTP 403"));
        assertTrue(report.contains("audio FIRST_BYTES"));
        assertTrue(report.contains("type=UMP"));
        assertTrue(report.contains("audio TRACK_BYTES 2"));
        assertTrue(report.contains("requests=2 denied403=1"));
        assertTrue(report.contains("audio READ_FAILED"));
        assertTrue(!report.contains("sig=") && !report.contains("googlevideo"));
        assertTrue(!report.contains(ENDPOINT));
    }

    @Test
    public void allowsOnlyOneDirectSwitchBeforePlaybackStarts() {
        final var pending = new SabrLog(null, false);
        assertTrue(pending.useDirectOnStartup(1, 5307));
        assertFalse(pending.useDirectOnStartup(1, 0));
        assertTrue(pending.snapshot().contains("DIRECT_FALLBACK posMs=5307 code=403"));

        for (final var event : List.of(SabrLog.Event.READY, SabrLog.Event.FIRST_FRAME)) {
            final var playing = new SabrLog(null, false);
            playing.player(event, 0, 0);
            assertFalse(playing.useDirectOnStartup(1, 0));
            assertEquals(0, playing.fallback());
        }

        final var stale = new SabrLog(null, false);
        SabrLog.reset();
        assertFalse(stale.useDirectOnStartup(1, 0));
    }

    @Test
    public void limitsTheLogAndInvalidatesOldItemsOnReset() {
        final SabrLog log = new SabrLog(null, false);
        SabrLog.activate(log);
        assertSame(log, SabrLog.latest());
        for (int i = 0; i < 118; i++) {
            log.player(SabrLog.Event.READY, i, 3);
        }
        final String report = log.snapshot();
        assertEquals(118, report.split("\n").length);
        assertTrue(report.contains("dropped=2"));
        assertTrue(report.contains("posMs=0 "));
        assertTrue(report.contains("posMs=39 "));
        assertTrue(report.contains("... omitted=2"));
        assertFalse(report.contains("posMs=40 "));
        assertFalse(report.contains("posMs=41 "));
        assertTrue(report.contains("posMs=42 "));
        assertTrue(report.contains("posMs=117 "));
        SabrLog.reset();
        SabrLog.activate(log);
        assertNull(SabrLog.latest());
        assertEquals("", log.snapshot());
    }

    @Test
    public void rejectsWrongPolicyRestartOrUnboundedDelay() throws IOException {
        for (final byte[] policy : new byte[][]{
                bytes(35, 3, 66, 1, 'x'), bytes(35, 2, 72, 1), bytes(35, 4, 32, 255, 255, 2)}) {
            final SabrDataSource source = source(new Script(join(initial(2), policy)));
            source.open(spec());
            assertThrows(IOException.class, () -> drain(source));
        }
    }

    @Test
    public void cancellationPreventsNextExchange() throws IOException {
        final Script script = new Script(initial(1));
        final SabrDataSource source = source(script);
        source.open(spec());
        assertEquals(1, source.read(new byte[1], 0, 1));
        source.cancel();
        assertThrows(InterruptedIOException.class, () -> drain(source));
        assertNull(source.getUri());
        assertEquals(1, script.requests.size());
    }

    @Test
    public void seekRequestsTimeAndReportsOnlyTheNewBufferedRange() throws IOException {
        final Script script = new Script(join(initial(4), segment(3, 20, 33)),
                segment(4, 30, 34), join(initial(1), segment(1, 0, 17)));
        final SabrDataSource source = source(script).forPlayback(40);
        final SabrMediaSource.TimelineIndex index = new SabrMediaSource.TimelineIndex(40);
        final long position = index.getSeekPoints(25700).first.position;
        assertEquals(25, position);
        assertEquals(39, index.getSeekPoints(40000).first.position);
        source.open(spec().buildUpon().setPosition(position).setHttpRequestHeaders(
                java.util.Collections.singletonMap("Icy-MetaData", "1")).build());
        assertArrayEquals(bytes(11, 33, 34), drain(source));
        assertNull(script.requests.get(0).header("Icy-MetaData"));
        assertNull(script.requests.get(0).header("Range"));
        final byte[] first = SabrWire.initialRequest(AUDIO, bytes(5), bytes(6));
        first[4] = 25;
        assertArrayEquals(first, script.body(0));
        assertArrayEquals(bytes(
                10, 6, 224, 1, 25, 192, 2, 1,
                18, 2, 8, 42,
                26, 21, 10, 2, 8, 42, 16, 20, 24, 10, 32, 3, 40, 3,
                50, 7, 8, 20, 16, 10, 24, 232, 7,
                42, 1, 5, 130, 1, 2, 8, 42,
                154, 1, 12, 10, 7, 128, 1, 1, 138, 1, 1, 'x', 18, 1, 6),
                script.body(1));
        source.close();
        source.open(spec());
        assertArrayEquals(bytes(11, 17), drain(source));
        assertArrayEquals(SabrWire.initialRequest(AUDIO, bytes(5), bytes(6)), script.body(2));
        source.close();
    }

    @Test
    public void rejectsSegmentsThatMissTheSeekTarget() throws IOException {
        for (final int start : new int[]{10, 30}) {
            final SabrDataSource source = source(new Script(
                    join(initial(4), segment(3, start, 33)))).forPlayback(40);
            source.open(spec().subrange(25));
            assertThrows(IOException.class, () -> drain(source));
            assertNull(source.getUri());
        }
    }

    @Test
    public void rejectsOutOfBoundsAndCallerHeadersInPlaybackMode() throws IOException {
        final SabrDataSource source = source(new Script()).forPlayback(40);
        assertThrows(IOException.class, () -> source.open(spec().subrange(40)));
        assertThrows(IOException.class, () -> source.open(spec().buildUpon()
                .setHttpRequestHeaders(java.util.Collections.singletonMap("Range", "bytes=0-"))
                .build()));
        assertThrows(IllegalArgumentException.class, () -> source.forPlayback(0));
    }

    @Test
    public void preventsCrossSessionPairing() throws IOException {
        final SabrDataSource sound = source(new Script());
        final SabrTrack video = new SabrTrack("v", 43, 0, "", false, 1, "x");
        final SabrDataSource other = new SabrDataSource(ENDPOINT, video, bytes(5), bytes(7));
        assertThrows(IllegalArgumentException.class,
                () -> SabrMediaSource.create(100, sound, other));
        assertThrows(IllegalArgumentException.class,
                () -> SabrMediaSource.create(100, sound, sound));
        assertTrue(sound.pairsWith(new SabrDataSource(ENDPOINT, video, bytes(5), bytes(6))));
    }

    @Test
    public void stopsAtExpiryBetweenSegmentsAndAfterASeek() throws IOException {
        final AtomicLong clock = new AtomicLong(99999);
        final Script script = new Script(join(initial(2), segment(1, 0, 12)));
        final SabrDataSource source = new SabrDataSource(ENDPOINT + "&expire=100",
                AUDIO, bytes(5), bytes(6), script, clock::get).forPlayback(20);
        source.open(spec());
        final byte[] data = new byte[1];
        assertEquals(1, source.read(data, 0, 1));
        assertEquals(1, source.read(data, 0, 1));
        assertEquals(12, data[0]);
        clock.incrementAndGet();
        assertThrows(SabrDataSource.ExpiredSessionException.class, () -> drain(source));
        assertNull(source.getUri());
        assertThrows(SabrDataSource.ExpiredSessionException.class,
                () -> source.open(spec().subrange(15)));
        assertNull(source.getUri());
        assertEquals(1, script.requests.size());
    }

    @Test
    public void refusesAmbiguousOrInvalidExpiryWithoutExposingTheValue() {
        for (final String value : new String[]{"", "123&expire=234", "-1", "fixture",
                "9999999999999999999"}) {
            final IOException error = assertThrows(IOException.class,
                    () -> new SabrDataSource(ENDPOINT + "&expire=" + value, AUDIO,
                            bytes(5), bytes(6), new Script()));
            assertEquals("Invalid SABR expiry", error.getMessage());
            assertNull(error.getCause());
        }
    }

    @Test
    public void cancellationInterruptsAnInFlightExchange() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch cancelled = new CountDownLatch(1);
        final Call call = mock(Call.class);
        when(call.execute()).thenAnswer(invocation -> {
            started.countDown();
            assertTrue(cancelled.await(5, TimeUnit.SECONDS));
            throw new InterruptedIOException("Cancelled fixture");
        });
        doAnswer(invocation -> {
            cancelled.countDown();
            return null;
        }).when(call).cancel();
        final SabrDataSource source = source(request -> call);
        final DataSpec request = spec();
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            final Future<?> pending = executor.submit(() ->
                    assertThrows(InterruptedIOException.class, () -> source.open(request)));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            source.cancel();
            pending.get(5, TimeUnit.SECONDS);
            assertNull(source.getUri());
            verify(call).cancel();
            verify(call).execute();
        } finally {
            executor.shutdownNow();
        }
    }

    private static byte[] tenSecondSegment(final int number) throws IOException {
        return timedSegment(number, (number - 1) * 10000L, 10000);
    }

    private static byte[] timedSegment(final int number, final long start, final long duration)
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

    // Match the b36a1 video response boundaries. Segment subdivisions and media are
    // synthetic, the server wait is shortened and no real session data is used.
    private static byte[] pendingBatch(final int first, final int count,
                                       final long start, final long end) throws IOException {
        final Buffer result = new Buffer().write(bytes(58, 2, 8, 2));
        if (first == 1) {
            result.write(initial(15));
        }
        for (int i = 0; i < count; i++) {
            final long from = start + (end - start) * i / count;
            final long to = start + (end - start) * (i + 1) / count;
            result.write(timedSegment(first + i, from, to - from));
        }
        return result.readByteArray();
    }

    @Test
    public void b58VideoRequirementEndsBothAudioWaitsWithoutAnotherCall() throws Exception {
        for (final boolean backoff : new boolean[]{false, true}) {
            final var state = new SabrAttestationState();
            final var log = new SabrLog(null, false);
            final var audioScript = new Script(pendingBatch(1, 7, 0, 69892),
                    backoff ? bytes(35, 3, 32, 192, 37) : policyOnly(true));
            final var sound = source(audioScript);
            sound.attachLog(log);
            final var audio = sound.forPlayback(120000, null, state, () -> 54916L);
            // The first gap contains only the other track. The scheduled request
            // then returns status 3, even though its HTTP status is still 200.
            final byte[] other = bytes(20, 8, 8, 3, 18, 1, 'v', 24, 140, 1,
                    21, 2, 3, 99, 22, 1, 3);
            final var script = new Script(pendingBatch(1, 10, 0, 60000),
                    join(policyOnly(true), other), bytes(47, 0, 58, 4, 8, 3, 16, 10));
            final var template = new SabrDataSource(ENDPOINT,
                    new SabrTrack("v", 42, 0, "", false, 1, "x"), bytes(5), bytes(6), script);
            template.attachLog(log);
            final var video = template.forPlayback(120000, null, state,
                    () -> script.requests.size() < 2 ? 45001L : 55029L);
            final var executor = Executors.newSingleThreadExecutor();
            try {
                audio.open(spec());
                final var waiting = executor.submit(() -> assertThrows(
                        SabrDataSource.ProtectionFailure.class, () -> drain(audio)));
                final String marker = backoff ? "audio SESSION_DELAY_MS 4800"
                        : "audio POLICY_RESUME_AT_MS 64892";
                final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (!log.snapshot().contains(marker) && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
                assertTrue(log.snapshot().contains(marker));
                video.open(spec());
                assertTrue(assertThrows(SabrDataSource.ProtectionFailure.class,
                        () -> drain(video)).isAttestationRequired());
                assertTrue(waiting.get(2, TimeUnit.SECONDS).isAttestationRequired());
                assertEquals(3, script.requests.size());
                assertEquals(2, audioScript.requests.size());
                final String report = log.snapshot();
                assertTrue(report.contains("video POLICY_RESUME_AT_MS 55000"));
                assertTrue(report.contains("video SUMMARY calls=3 httpErrors=0 callFailures=0"
                        + " waits=1"));
                assertTrue(report.contains("lastMediaEndMs=60000 lastMediaCall=3"));
                assertTrue(report.contains("lastMediaEndMs=69892 lastMediaCall=1"));
                assertTrue(report.contains("call=5 aheadMs=4971"));
                assertTrue(report.contains("call=5 deliveredBytes=0 lifetimeMs="));
                assertTrue(report.contains("firstRequirement atMs="));
                assertTrue(report.contains("video READ_FAILED 3 lastCall=5"));
                assertTrue(report.contains("video ATTESTATION_REQUIRED rn=2"
                        + " requestPositionMs=55029 endMs=60000 lastSegment=10"));
                assertTrue(report.contains("STREAM_PROTECTION(status=3 maxRetries=10)"
                        + " protectionPending=false"));
                assertTrue(report.contains("audio ATTESTATION_BLOCKED 2"));
                assertEquals(0, log.fallback());
            } finally {
                audio.cancel();
                video.close();
                executor.shutdownNow();
            }
        }
    }

    @Test
    public void sameBufferedBoundaryContinuesOnlyWithSuppliedMediaAfterConfirmation()
            throws IOException {
        for (final boolean required : new boolean[]{true, false}) {
            final var script = new Script(bytes(35, 2, 32, 1),
                    pendingBatch(1, 3, 0, 18051),
                    pendingBatch(4, 4, 18051, 36569),
                    pendingBatch(8, 4, 36569, 57090),
                    pendingBatch(12, 1, 57090, 62095),
                    required ? bytes(47, 0, 58, 4, 8, 3, 16, 10)
                            : join(bytes(47, 0, 58, 2, 8, 1), timedSegment(13, 62095, 10000)),
                    timedSegment(14, 72095, 10000), timedSegment(15, 82095, 10000));
            final var video = new SabrTrack("v", 42, 0, "", false, 1, "x");
            final var source = new SabrDataSource(ENDPOINT, video, bytes(5), bytes(6), script);
            final var log = new SabrLog(null, true);
            source.attachLog(log);
            final var loader = source.forPlayback(92095);
            loader.open(spec());
            try {
                final byte[] data = new byte[1];
                for (int i = 0; i <= 12; i++) {
                    assertEquals(1, loader.read(data, 0, 1));
                    assertEquals(i == 0 ? 11 : i, data[0]);
                }
                if (required) {
                    final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                            () -> drain(loader));
                    assertTrue(failure.isAttestationRequired());
                    assertEquals(6, script.requests.size());
                    assertTrue(log.snapshot().contains("outcome=ATTESTATION_REQUIRED"));
                } else {
                    assertArrayEquals(bytes(13, 14, 15), drain(loader));
                    assertEquals(8, script.requests.size());
                    assertTrue(log.snapshot().contains("STREAM_PROTECTION(status=1"));
                }
                assertTrue(log.snapshot().contains("video REQUEST 5 itag=42 endMs=62095"
                        + " lastSegment=12"));
                assertEquals(0, log.fallback());
            } finally {
                loader.close();
            }
        }
    }

    @Test
    public void deliversThirtyMinutesOfSyntheticTimelineWithoutSkippingOrReplaying()
            throws IOException {
        final byte[][] responses = new byte[180][];
        final byte[] expected = new byte[181];
        expected[0] = 11;
        for (int i = 0; i < responses.length; i++) {
            responses[i] = tenSecondSegment(i + 1);
            expected[i + 1] = (byte) (i + 1);
        }
        // The last segment number, 180, requires a two-byte protobuf varint.
        responses[0] = join(bytes(42, 10, 10, 1, 'v', 18, 2, 8, 42, 32, 180, 1,
                20, 11, 8, 1, 18, 1, 'v', 24, 42, 64, 1, 112, 1,
                21, 2, 1, 11, 22, 1, 1), responses[0]);
        final Script script = new Script(responses);
        final SabrDataSource source = source(script).forPlayback(1800000);
        source.open(spec());
        try {
            assertArrayEquals(expected, drain(source));
            assertEquals(180, script.requests.size());
            for (int i = 0; i < responses.length; i++) {
                assertEquals(Integer.toString(i),
                        script.requests.get(i).url().queryParameter("rn"));
                final CodedInputStream body = CodedInputStream.newInstance(script.body(i));
                assertEquals(10, body.readTag());
                final CodedInputStream state = CodedInputStream.newInstance(body.readByteArray());
                assertEquals(224, state.readTag());
                // The offline reader drains without advancing an actual player.
                assertEquals(0, state.readInt64());
                if (i > 0) {
                    assertEquals(i * 10000L, numericField(messageField(script.body(i), 3), 3));
                }
            }
        } finally {
            source.close();
        }
    }

    private static SabrDataSource versioned(final Script script, final long version,
                                             final int expiry, final AtomicLong clock)
            throws IOException {
        return new SabrDataSource(ENDPOINT + "&expire=" + expiry,
                new SabrTrack("v", 42, version, "", true, 1, "x"),
                bytes(expiry), bytes(expiry + 1), script, clock::get);
    }

    private static byte[] versionedStart() {
        return bytes(42, 11, 10, 1, 'v', 18, 4, 8, 42, 16, 7, 32, 2,
                20, 13, 8, 1, 18, 1, 'v', 24, 42, 32, 7, 64, 1, 112, 1,
                21, 2, 1, 11, 22, 1, 1,
                20, 17, 8, 2, 18, 1, 'v', 24, 42, 32, 7, 72, 1, 88, 0, 96, 10, 112, 1,
                21, 2, 2, 12, 22, 1, 2, 35, 3, 58, 1, 77);
    }

    @Test
    public void renewsAtConfirmedBoundaryWithoutLeakingTheOldCookie() throws IOException {
        final AtomicLong clock = new AtomicLong(99000);
        final Script first = new Script(versionedStart());
        final Script second = new Script(bytes(
                20, 17, 8, 2, 18, 1, 'v', 24, 42, 32, 7, 72, 2, 88, 10, 96, 10, 112, 1,
                21, 2, 2, 13, 22, 1, 2));
        final SabrDataSource original = versioned(first, 7, 100, clock);
        final AtomicInteger attempts = new AtomicInteger();
        final SabrRenewal renewal = new SabrRenewal(new SabrRenewal.Tracks(original, null), () -> {
            attempts.incrementAndGet();
            return new SabrRenewal.Tracks(versioned(second, 7, 110, clock), null);
        });
        final SabrDataSource source = original.forPlayback(20, renewal);
        source.open(spec());
        final byte[] buffer = new byte[2];
        assertEquals(1, source.read(buffer, 0, 1));
        assertEquals(1, source.read(buffer, 1, 1));
        assertArrayEquals(bytes(11, 12), buffer);
        clock.set(100000);
        assertArrayEquals(bytes(13), drain(source));
        source.close();
        assertEquals(1, first.requests.size());
        assertEquals(1, second.requests.size());
        assertEquals(ENDPOINT + "&expire=110&rn=0", second.requests.get(0).url().toString());
        // Retain the completed range, use only the replacement config and token, drop cookie 77.
        assertArrayEquals(bytes(
                10, 6, 224, 1, 0, 192, 2, 1,
                18, 4, 8, 42, 16, 7,
                26, 23, 10, 4, 8, 42, 16, 7, 16, 0, 24, 10, 32, 1, 40, 1,
                50, 7, 8, 0, 16, 10, 24, 232, 7,
                42, 1, 110, 130, 1, 4, 8, 42, 16, 7,
                154, 1, 12, 10, 7, 128, 1, 1, 138, 1, 1, 'x', 18, 1, 111), second.body(0));
        clock.set(110000);
        assertThrows(SabrDataSource.ExpiredSessionException.class, () -> source.open(spec()));
        assertEquals(1, attempts.get());
    }

    @Test
    public void refusesChangedOrStaleReplacementsBeforeAnyNetworkCall() throws IOException {
        final AtomicLong clock = new AtomicLong(100000);
        final SabrDataSource old = versioned(new Script(), 7, 100, clock);
        for (final SabrDataSource invalid : new SabrDataSource[]{
                versioned(new Script(), 8, 110, clock),
                versioned(new Script(), 7, 100, clock)}) {
            final AtomicInteger attempts = new AtomicInteger();
            final SabrRenewal renewal = new SabrRenewal(new SabrRenewal.Tracks(old, null), () -> {
                attempts.incrementAndGet();
                return new SabrRenewal.Tracks(invalid, null);
            });
            for (int i = 0; i < 2; i++) {
                final SabrDataSource loader = old.forPlayback(20, renewal);
                assertThrows(IOException.class, () -> loader.open(spec()));
            }
            assertEquals(1, attempts.get());
        }
    }

    @Test
    public void denialDoesNotTriggerRenewal() throws IOException {
        final SabrDataSource old = versioned(new Script((byte[]) null), 7, 100,
                new AtomicLong(99000));
        final SabrRenewal renewal = new SabrRenewal(new SabrRenewal.Tracks(old, null), () -> {
            throw new AssertionError("Unexpected renewal");
        });
        final SabrDataSource loader = old.forPlayback(20, renewal);
        assertEquals("SABR HTTP 403",
                assertThrows(IOException.class, () -> loader.open(spec())).getMessage());
    }

    @Test
    public void twoConcurrentLoadersShareOneRenewal() throws Exception {
        final AtomicLong clock = new AtomicLong(100000);
        final SabrDataSource audio = versioned(new Script(), 7, 100, clock);
        final SabrTrack picture = new SabrTrack("v", 43, 8, "", false, 1, "x");
        final SabrDataSource video = new SabrDataSource(ENDPOINT + "&expire=100",
                picture, bytes(100), bytes(101), new Script(), clock::get);
        final SabrDataSource nextAudio = versioned(new Script(), 7, 110, clock);
        final SabrDataSource nextVideo = new SabrDataSource(ENDPOINT + "&expire=110",
                picture, bytes(110), bytes(111), new Script(), clock::get);
        final AtomicInteger attempts = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(2);
        final SabrRenewal renewal = new SabrRenewal(new SabrRenewal.Tracks(audio, video), () -> {
            attempts.incrementAndGet();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            return new SabrRenewal.Tracks(nextAudio, nextVideo);
        });
        final ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            final Future<SabrDataSource> a = executor.submit(() -> {
                started.countDown();
                return renewal.replacement(true);
            });
            final Future<SabrDataSource> v = executor.submit(() -> {
                started.countDown();
                return renewal.replacement(false);
            });
            assertSame(nextAudio, a.get(10, TimeUnit.SECONDS));
            assertSame(nextVideo, v.get(10, TimeUnit.SECONDS));
            assertEquals(1, attempts.get());
        } finally {
            executor.shutdownNow();
        }
    }
}

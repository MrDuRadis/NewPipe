/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.schabi.newpipe.extractor.ServiceList.YouTube;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import android.net.Uri;

import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.protobuf.CodedInputStream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult;
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager;
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper;
import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseDemuxedStream;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeSabrStream;

import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.player.stream.StreamCatalog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.ResponseBody;
import okio.Buffer;

/** Exercise the real WEB extractor and data source, replacing only the network and Android URI. */
public final class SabrExtractorAdapterTest {
    private static final String VIDEO = "testVideo01";
    private static final String ENDPOINT = "https://r2.googlevideo.com/videoplayback"
            + "?expire=4102444800";
    private static final String VERSION = "2.20261201.00.00";
    private final Downloader previous = NewPipe.getDownloader();

    @Before
    public void setup() {
        YoutubeJavaScriptPlayerManager.clearAllCaches();
        YoutubeParsingHelper.resetClientVersion();
        YoutubeStreamExtractor.setPoTokenProvider(id -> {
            final var diagnostics = new PoTokenDiagnostics(PoTokenDiagnostics.Origin.FRESH,
                    System.nanoTime(), System.currentTimeMillis() + 600000,
                    PoTokenDiagnostics.WebViewIntegrityConfig.DEFAULT_ENABLED);
            SabrProofAudit.issued(diagnostics, "-g==");
            return new PoTokenResult("fixture-visitor", "fixture-player", "-g==", diagnostics);
        });
        NewPipe.init(new Downloader() {
            @Override
            public Response execute(final Request request) {
                final String url = request.url();
                final String body;
                if (url.endsWith("/iframe_api")) {
                    body = "player\\/1234abcd\\/";
                } else if (url.endsWith("/base.js")) {
                    body = "signatureTimestamp:21003";
                } else if (url.endsWith("/sw.js_data")) {
                    body = "[[0,0,[[[" + "0,".repeat(16) + "\"" + VERSION + "\"]]]]]";
                } else if (url.contains("/visitor_id?") || url.contains("/next?")) {
                    body = "{\"responseContext\":{\"visitorData\":\"synthetic-visitor-data\"}}";
                } else if (url.contains("/player?")) {
                    final boolean web = !url.startsWith(YoutubeParsingHelper.YOUTUBEI_V1_GAPIS_URL);
                    if (web) {
                        final String data = new String(request.dataToSend(),
                                StandardCharsets.UTF_8);
                        assertTrue(data.contains("\"signatureTimestamp\":21003"));
                        assertTrue(data.contains("watch?v=" + VIDEO));
                        // These are synthetic inputs, deliberately distinct. The WEB proof
                        // and visitor must belong to the same provider result.
                        assertTrue(data.contains("\"visitorData\":\"fixture-visitor\""));
                        assertTrue(!data.contains("synthetic-visitor-data"));
                        assertTrue(data.contains("\"poToken\":\"fixture-player\""));
                        assertTrue(!data.contains("-g=="));
                    }
                    body = player(web);
                } else {
                    throw new AssertionError("Unexpected extractor request");
                }
                return new Response(200, "fixture", Map.of(), body, url);
            }
        }, NewPipe.getPreferredLocalization(), NewPipe.getPreferredContentCountry());
    }

    @After
    public void reset() {
        YoutubeJavaScriptPlayerManager.clearAllCaches();
        YoutubeStreamExtractor.setPoTokenProvider(null);
        YoutubeParsingHelper.resetClientVersion();
        NewPipe.init(previous, NewPipe.getPreferredLocalization(),
                NewPipe.getPreferredContentCountry());
    }

    private static String player(final boolean web) {
        final String extra = web ? "\"serverAbrStreamingUrl\":\"" + ENDPOINT + "\","
                : "";
        return """
                {"videoDetails":{"videoId":"%s"},"playabilityStatus":{"status":"OK"},
                 "streamingData":{%s"adaptiveFormats":[
                    {"itag":140,"mimeType":"audio/mp4","lastModified":"7",
                     "url":"https://r1.googlevideo.com/videoplayback?itag=140"},
                    {"itag":137,"mimeType":"video/mp4; codecs=\\\"avc1.4d401f\\\"",
                     "projectionType":"RECTANGULAR","width":1920,"height":1080,
                     "lastModified":"8"}]},
                 "playerConfig":{"mediaCommonConfig":{"mediaUstreamerRequestConfig":{
                    "videoPlaybackUstreamerConfig":"_w=="}}}}
                """.formatted(VIDEO, extra);
    }

    @Test
    public void offersOnlyWebTracksToTheInternalPlayer() throws Exception {
        final String url = "https://www.youtube.com/watch?v=" + VIDEO;
        final var extractor = YouTube.getStreamExtractor(url);
        extractor.fetchPage();
        final StreamInfo info = new StreamInfo(YouTube.getServiceId(), url, url,
                StreamType.VIDEO_STREAM, VIDEO, "Fixture", 0);
        info.setStreams(extractor.getStreams());
        final var web = StreamCatalog.web(info);
        assertEquals(1, web.getAudioStreams().size());
        assertEquals(1, web.getVideoOnlyStreams().size());
        assertEquals("1080p", web.getVideoOnlyStreams().get(0).getResolution());
        assertTrue(web.getAudioStreams().get(0).getTrack()
                == web.getManifest().getDemuxedAudioStreams().get(0));
        assertTrue(!web.getVideoOnlyStreams().get(0).isUrl());
        final var direct = StreamCatalog.direct(info);
        assertEquals(1, direct.getAudioStreams().size());
        assertTrue(direct.getVideoOnlyStreams().isEmpty());
        assertTrue(direct.getAudioStreams().get(0).isUrl());
    }

    @Test
    public void keepsExtractorTimingSeparateFromMediaRequests() throws Exception {
        final var extractor = YouTube.getStreamExtractor(
                "https://www.youtube.com/watch?v=" + VIDEO);
        extractor.fetchPage();
        extractor.getStreams();
        final var report = (WebSabrSession.Report) extractor.getStreamDiagnostics();
        final var log = new SabrLog(report.status(), false);
        log.extraction(report);
        final String text = log.snapshot();
        assertTrue(text.contains("requests=0 denied403=0"));
        assertTrue(text.contains("preparation=NOT_NEEDED"));
        assertTrue(report.webMs() >= 0 && report.prepareMs() >= 0);
        assertTrue(!text.contains(VIDEO) && !text.contains(ENDPOINT));
    }

    private static YoutubeSabrStream extract() throws Exception {
        final var extractor = YouTube.getStreamExtractor(
                "https://www.youtube.com/watch?v=" + VIDEO);
        extractor.fetchPage();
        return extractor.getStreams().stream().filter(YoutubeSabrStream.class::isInstance)
                .map(YoutubeSabrStream.class::cast).findFirst().orElseThrow();
    }

    private static YoutubeBaseDemuxedStream audio(final YoutubeSabrStream stream) {
        return (YoutubeBaseDemuxedStream) stream.getDemuxedAudioStreams().get(0);
    }

    private static byte[] payload(final int number) {
        final Buffer data = new Buffer();
        if (number == 1) {
            data.write(bytes(42, 22, 10, 11)).writeUtf8(VIDEO)
                    .write(bytes(18, 5, 8, 140, 1, 16, 7, 32, 2));
            data.write(bytes(20, 24, 8, 1, 18, 11)).writeUtf8(VIDEO)
                    .write(bytes(24, 140, 1, 32, 7, 64, 1, 112, 1,
                            21, 2, 1, 10, 22, 1, 1));
        }
        data.write(bytes(20, 28, 8, 2, 18, 11)).writeUtf8(VIDEO)
                .write(bytes(24, 140, 1, 32, 7, 72, number, 88, (number - 1) * 10,
                        96, 10, 112, 1, 21, 2, 2, 10 + number, 22, 1, 2));
        return data.readByteArray();
    }

    @Test
    public void deliversOnlyTheSelectedTrackAcrossTwoResponses() throws Exception {
        final YoutubeSabrStream stream = extract();
        final List<byte[]> bodies = new ArrayList<>();
        final SabrDataSource source = SabrExtractorAdapter.create(VIDEO, stream, audio(stream),
                request -> {
                    assertEquals(ENDPOINT + "&rn=" + bodies.size(), request.url().toString());
                    final Call call = mock(Call.class);
                    try {
                        final Buffer buffer = new Buffer();
                        request.body().writeTo(buffer);
                        bodies.add(buffer.readByteArray());
                        final ResponseBody media = ResponseBody.create(payload(bodies.size()),
                                MediaType.get("application/vnd.yt-ump"));
                        when(call.execute()).thenReturn(new okhttp3.Response.Builder()
                                .request(request).protocol(Protocol.HTTP_1_1).code(200)
                                .message("fixture").body(media).build());
                    } catch (final IOException error) {
                        throw new AssertionError(error);
                    }
                    return call;
                });
        final Uri uri = mock(Uri.class);
        when(uri.toString()).thenReturn(SabrDataSource.TRACK_URI);
        final Buffer result = new Buffer();
        try {
            source.open(new DataSpec.Builder().setUri(uri).build());
            final byte[] buffer = new byte[8];
            int count;
            while ((count = source.read(buffer, 0, buffer.length)) != -1) {
                result.write(buffer, 0, count);
            }
        } finally {
            source.close();
        }
        assertArrayEquals(bytes(10, 11, 12), result.readByteArray());
        assertEquals(2, bodies.size());
        final SabrTrack expected = new SabrTrack(VIDEO, 140, 7, "", true, 1, VERSION);
        assertArrayEquals(SabrWire.initialRequest(expected, bytes(255), bytes(250)), bodies.get(0));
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

    @Test
    public void preservesProviderProofAcrossWaitAndContinuationWithoutRetryingRequired()
            throws Exception {
        final YoutubeSabrStream stream = extract();
        assertEquals("-g==", stream.getPoToken());
        final byte[][] responses = {
                bytes(57, 12, 8, 13, 16, 1, 26, 2, 77, 78, 32, 1, 40, 2,
                        35, 5, 32, 1, 58, 1, 55),
                new Buffer().write(bytes(58, 2, 8, 2)).write(payload(1))
                        .write(bytes(35, 3, 58, 1, 77)).readByteArray(),
                bytes(58, 4, 8, 3, 16, 10)
        };
        final List<byte[]> bodies = new ArrayList<>();
        final SabrDataSource source = SabrExtractorAdapter.create(VIDEO, stream, audio(stream),
                request -> {
                    assertEquals(List.of("https://www.youtube.com"), request.headers("Origin"));
                    assertEquals(List.of("https://www.youtube.com"), request.headers("Referer"));
                    assertEquals("application/vnd.yt-ump", request.header("Accept"));
                    assertEquals("identity", request.header("Accept-Encoding"));
                    assertNull(request.header("Cookie"));
                    assertNull(request.header("Authorization"));
                    final int index = bodies.size();
                    if (index >= responses.length) {
                        throw new AssertionError("Unexpected POST after attestation requirement");
                    }
                    assertEquals(ENDPOINT + "&rn=" + index, request.url().toString());
                    final Call call = mock(Call.class);
                    try {
                        final Buffer buffer = new Buffer();
                        request.body().writeTo(buffer);
                        // This mock has no network interceptor. Model OkHttp's write callback.
                        request.tag(SabrCallTrace.class).requestBodyEnd(call, buffer.size());
                        bodies.add(buffer.readByteArray());
                        when(call.execute()).thenReturn(new okhttp3.Response.Builder()
                                .request(request).protocol(Protocol.HTTP_1_1).code(200)
                                .message("fixture").body(ResponseBody.create(responses[index],
                                        MediaType.get("application/vnd.yt-ump"))).build());
                    } catch (final IOException error) {
                        throw new AssertionError(error);
                    }
                    return call;
                });
        final Uri uri = mock(Uri.class);
        when(uri.toString()).thenReturn(SabrDataSource.TRACK_URI);
        final var log = new SabrLog(null, true);
        source.attachLog(log);
        try {
            source.open(new DataSpec.Builder().setUri(uri).build());
            final byte[] buffer = new byte[1];
            assertEquals(1, source.read(buffer, 0, 1));
            assertEquals(10, buffer[0]);
            assertEquals(1, source.read(buffer, 0, 1));
            assertEquals(11, buffer[0]);
            final var failure = assertThrows(SabrDataSource.ProtectionFailure.class,
                    () -> source.read(buffer, 0, 1));
            assertTrue(failure.isAttestationRequired());
            assertTrue(!failure.isOpeningOf(log));
        } finally {
            source.close();
        }
        assertEquals(3, bodies.size());
        for (final byte[] body : bodies) {
            // Validate the actual serialized POST, without rebuilding an expected request
            // using the same encoder under test. The provider's streaming proof is unchanged.
            assertArrayEquals(bytes(250), messageField(messageField(body, 19), 2));
        }
        final byte[] afterWait = messageField(bodies.get(1), 19);
        final byte[] continuation = messageField(bodies.get(2), 19);
        assertArrayEquals(bytes(55), messageField(afterWait, 3));
        assertArrayEquals(bytes(77), messageField(continuation, 3));
        assertArrayEquals(bytes(8, 13, 18, 2, 77, 78), messageField(afterWait, 5));
        assertArrayEquals(bytes(8, 13, 18, 2, 77, 78), messageField(continuation, 5));
        final String report = log.snapshot();
        assertTrue(report.contains("outcome=CONTROL_WAIT"));
        assertTrue(report.contains("outcome=COMPLETE_PENDING"));
        assertTrue(report.contains("outcome=ATTESTATION_REQUIRED"));
        assertTrue(log.protectionReport().required());
        assertEquals(SabrLog.Protection.REQUIRED, log.protectionReport().audio());
        assertEquals(SabrLog.Protection.UNSEEN, log.protectionReport().video());
        assertTrue(report.contains("firstPendingCall=2 firstConfirmedCall=0"));
        assertTrue(report.contains("proofMatches=3 verifiedWrites=3 firstProofGapCall=0"));
        assertTrue(report.contains("call=3 proofPath=MATCH bodyWrite=COMPLETE"));
        assertTrue(report.contains("cookieMatches=2 contextMatches=2 firstStateGapCall=0"));
        assertTrue(report.contains("timedCalls=0 firstTimedCall=0 lastAbrElapsedMs=-1"));
        assertTrue(!report.contains("-g==") && !report.contains("fixture-visitor"));
        assertTrue(report.lines().anyMatch(line -> line.contains("outcome=ATTESTATION_REQUIRED")
                && line.contains("proofOrigin=FRESH") && line.contains("proofAgeMs=")
                && line.contains("proofLocalRemainingMs=")
                && line.contains("webViewIntegrityConfig=DEFAULT_ENABLED")));
        assertTrue(report.lines().anyMatch(line -> line.contains("REQUEST 0")
                && line.contains("proofKind=WEB_STREAMING_URL")
                && line.contains("webViewIntegrityConfig=DEFAULT_ENABLED")));
        assertTrue(!report.contains("fixture-player") && !report.contains("-g==")
                && !report.contains("fixture-visitor"));
    }

    @Test
    public void keepsProofObservationsWithTheOriginalManifest() throws Exception {
        final YoutubeSabrStream initial = extract();
        YoutubeStreamExtractor.setPoTokenProvider(id ->
                new PoTokenResult("fixture-visitor", "fixture-player", "-g==",
                        new PoTokenDiagnostics(PoTokenDiagnostics.Origin.REUSED,
                                System.nanoTime(), null,
                                PoTokenDiagnostics.WebViewIntegrityConfig.UNSUPPORTED)));
        final YoutubeSabrStream other = extract();
        assertEquals(PoTokenDiagnostics.Origin.FRESH,
                initial.getSabrData().getProofDiagnostics().snapshot().origin());
        assertEquals(PoTokenDiagnostics.Origin.REUSED,
                other.getSabrData().getProofDiagnostics().snapshot().origin());
        assertEquals(PoTokenDiagnostics.WebViewIntegrityConfig.DEFAULT_ENABLED,
                initial.getSabrData().getProofDiagnostics().snapshot().webViewIntegrityConfig());
        assertEquals(PoTokenDiagnostics.WebViewIntegrityConfig.UNSUPPORTED,
                other.getSabrData().getProofDiagnostics().snapshot().webViewIntegrityConfig());
    }

    @Test
    public void rejectsAnEqualTrackFromAnotherExtraction() throws Exception {
        final YoutubeSabrStream original = extract();
        final YoutubeBaseDemuxedStream other = audio(extract());
        assertThrows(IOException.class,
                () -> SabrExtractorAdapter.openTrack(VIDEO, original, other));
    }

    @Test
    public void reextractsTheSameTwoTracksWithTheRegisteredProvider() throws Exception {
        final YoutubeSabrStream initial = extract();
        final YoutubeBaseDemuxedStream video =
                (YoutubeBaseDemuxedStream) initial.getDemuxedVideoStreams().get(0);
        final SabrRenewal.Tracks renewed = SabrExtractorAdapter.refresh(
                VIDEO, audio(initial).getItag(), video.getItag());
        assertTrue(renewed.audio.pairsWith(renewed.video));
    }

    @Test
    public void missingRequestedTrackFailsTheEntireSelection() throws Exception {
        final YoutubeSabrStream initial = extract();
        assertThrows(IOException.class, () -> SabrExtractorAdapter.refresh(
                VIDEO, audio(initial).getItag(), audio(initial).getItag()));
    }
}

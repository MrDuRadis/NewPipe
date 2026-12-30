/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.schabi.newpipe.extractor.ServiceList.YouTube;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import android.net.Uri;

import com.google.android.exoplayer2.upstream.DataSpec;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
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
        YoutubeStreamExtractor.setPoTokenProvider(id ->
                new PoTokenResult("fixture-visitor", "fixture-player", "-g=="));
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

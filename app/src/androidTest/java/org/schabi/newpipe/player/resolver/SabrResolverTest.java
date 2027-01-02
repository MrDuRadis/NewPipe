// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.resolver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.extractor.ServiceList.YouTube;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.PopupMenu;

import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.HttpResponseException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;
import org.schabi.newpipe.extractor.services.youtube.stream.Itag;
import org.schabi.newpipe.extractor.services.youtube.stream.SabrData;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseAudioDemuxedStream;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeBaseVideoDemuxedStream;
import org.schabi.newpipe.extractor.services.youtube.stream.YoutubeSabrStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.StreamingProtocol;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.HttpDeliverySource;
import org.schabi.newpipe.extractor.stream.deliverysource.uri.UriObject;
import org.schabi.newpipe.extractor.stream.impl.UriAudioStream;
import org.schabi.newpipe.extractor.stream.impl.UriMuxedStream;
import org.schabi.newpipe.extractor.stream.impl.base.BaseVideoStreamImpl;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;
import org.schabi.newpipe.extractor.stream.mediaformat.AudioMediaFormat;
import org.schabi.newpipe.extractor.stream.mediaformat.VideoMediaFormat;
import org.schabi.newpipe.player.datasource.sabr.SabrBatch;
import org.schabi.newpipe.player.datasource.sabr.SabrLog;
import org.schabi.newpipe.player.datasource.sabr.SabrDataSource;
import org.schabi.newpipe.player.datasource.sabr.SabrMp4Test;
import org.schabi.newpipe.player.helper.PlayerDataSource;
import org.schabi.newpipe.player.mediaitem.MediaItemTag;
import org.schabi.newpipe.player.mediaitem.StreamInfoTag;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.player.playqueue.SinglePlayQueue;
import org.schabi.newpipe.player.stream.StreamCatalog;
import org.schabi.newpipe.player.stream.VideoStream;
import org.schabi.newpipe.player.ui.VideoQualityMenu;
import org.schabi.newpipe.util.InfoCache;

import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Resolve sources exactly as the queue does, without preparing a network connection. */
@RunWith(AndroidJUnit4.class)
public final class SabrResolverTest {
    private static final String URL = "https://fixture.googlevideo.com/videoplayback";
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private boolean previous;

    private void enable(final boolean value) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean(context.getString(R.string.web_sabr_key), value).apply();
    }

    @Before
    public void optIn() {
        previous = SabrPlayback.isEnabled(context);
        enable(true);
    }

    @After
    public void restore() {
        enable(previous);
    }

    @Test
    public void liveProbeReportsOnlyTheExtractionCategory() {
        final String sensitive = "https://private.invalid/watch?token=redacted";
        final var unavailable = new ContentNotAvailableException(sensitive);
        final var parsing = new ParsingException(sensitive);
        assertEquals("EXTRACTION_UNAVAILABLE",
                YouTubeSabrLiveTest.extractionFailure(unavailable, null));
        assertEquals("EXTRACTION_PARSING", YouTubeSabrLiveTest.extractionFailure(parsing));
        final var early = new WebSabrSession.Report(WebSabrSession.Status.NOT_REQUESTED,
                WebSabrSession.Preparation.NOT_RUN, -1, -1);
        assertEquals("EXTRACTION_UNAVAILABLE_BEFORE_WEB",
                YouTubeSabrLiveTest.extractionFailure(unavailable, early));
        final var web = new WebSabrSession.Report(WebSabrSession.Status.AVAILABLE,
                WebSabrSession.Preparation.NOT_RUN, 0, -1);
        assertEquals("EXTRACTION_PARSING_WEB_AVAILABLE", YouTubeSabrLiveTest.extractionFailure(
                new ContentNotAvailableException(sensitive, parsing), web));
        assertEquals("EXTRACTION_SIGN_IN_VERIFICATION",
                YouTubeSabrLiveTest.extractionFailure(new ContentNotAvailableException(sensitive,
                        new SignInConfirmNotBotException(sensitive))));
        assertEquals("EXTRACTION_HTTP",
                YouTubeSabrLiveTest.extractionFailure(new HttpResponseException(sensitive)));
        assertEquals("EXTRACTION_DNS", YouTubeSabrLiveTest.extractionFailure(
                new IllegalStateException(sensitive, new UnknownHostException(sensitive))));
        assertEquals("EXTRACTION_FAILED",
                YouTubeSabrLiveTest.extractionFailure(new IllegalStateException(sensitive)));
    }

    private static Itag itag(final int id) {
        return new Itag(id, null, null, null, null, null, null, null, 7L, 30000L);
    }

    private static HttpDeliverySource endpoint(final HttpDeliverySource.HttpMethod method) {
        return new HttpDeliverySource(new UriObject(URL, -1, null), List.of(), Map.of(),
                method, null);
    }

    private static StreamInfo info(final String token) {
        final StreamInfo result = new StreamInfo(YouTube.getServiceId(), URL, URL,
                StreamType.VIDEO_STREAM, "abcdefghijk", "Fixture", 0);
        result.setDuration(30);
        final var audio = new YoutubeBaseAudioDemuxedStream("a", "English", Locale.ENGLISH,
                false, AudioMediaFormat.M4A, 128000, 44100, 2, AudioTrackType.ORIGINAL,
                false, "mp4a.40.2", itag(140), null, null);
        final var video = new YoutubeBaseVideoDemuxedStream("v", "720p", false,
                VideoMediaFormat.MP4, BaseVideoStream.ProjectionType.RECTANGULAR,
                1000000, 1280, 720, 30, "avc1.4d401f", false, itag(136), null);
        result.setStreams(List.of(new YoutubeSabrStream("web", List.of(audio), List.of(video),
                List.of(), new SabrData("AQ==", 1, "test"), token,
                endpoint(HttpDeliverySource.HttpMethod.POST))));
        return result;
    }

    private static MediaItemTag tag(final MediaSource source, final StreamInfo info) {
        assertNotNull(source);
        final var item = source.getMediaItem();
        assertEquals(SabrDataSource.TRACK_URI, item.localConfiguration.uri.toString());
        final MediaItemTag tag = MediaItemTag.from(item).get();
        assertSame(info, tag.getMaybeStreamInfo().get());
        final var selected = tag.getMaybeAudioTrack().get().getSelectedAudioStream();
        assertEquals(128, selected.getAverageBitrate());
        assertEquals(Locale.ENGLISH, selected.getAudioLocale());
        return tag;
    }

    private VideoPlaybackResolver videoPlayer(final PlayerDataSource data) {
        return new VideoPlaybackResolver(context, data,
                new VideoPlaybackResolver.QualityResolver() {
                    @Override
                    public int getDefaultResolutionIndex(final List<VideoStream> videos) {
                        return 0;
                    }

                    @Override
                    public int getOverrideResolutionIndex(final List<VideoStream> videos,
                                                          final String resolution) {
                        return 0;
                    }
                });
    }

    private static StreamInfo unavailable(final WebSabrSession.Status status) {
        return new StreamInfo(YouTube.getServiceId(), URL, URL, StreamType.VIDEO_STREAM,
                "abcdefghijk", "Fixture", 0) {
            @Override
            public WebSabrSession.Status getStreamDiagnostics() {
                return status;
            }
        };
    }

    @Test
    public void invalidatesOnlyStreamEntriesForTheSelectedService() {
        final var cache = InfoCache.getInstance();
        final int service = YouTube.getServiceId();
        final var fixture = info("Ag==");
        cache.putInfo(service, URL, fixture, InfoCache.Type.STREAM);
        cache.putInfo(service, URL, fixture, InfoCache.Type.COMMENTS);
        try {
            assertSame(fixture, cache.getFromKey(service, URL, InfoCache.Type.STREAM));
            cache.removeStreamInfo(service + 1);
            assertSame(fixture, cache.getFromKey(service, URL, InfoCache.Type.STREAM));
            cache.removeStreamInfo(service);
            assertNull(cache.getFromKey(service, URL, InfoCache.Type.STREAM));
            assertSame(fixture, cache.getFromKey(service, URL, InfoCache.Type.COMMENTS));
        } finally {
            cache.removeInfo(service, URL, InfoCache.Type.STREAM);
            cache.removeInfo(service, URL, InfoCache.Type.COMMENTS);
        }
    }

    @Test
    public void distinguishesWebFailuresForEachItem() {
        final var missing = unavailable(WebSabrSession.Status.NO_CONFIG);
        final var denied = unavailable(WebSabrSession.Status.HTTP_ERROR);
        final var first = SabrPlayback.resolve(context, missing, null, null, null);
        final var second = SabrPlayback.resolve(context, denied, null, null, null);
        assertNull(first.source);
        assertNull(second.source);
        assertEquals(R.string.sabr_web_no_config, first.reason);
        assertEquals(R.string.sabr_web_http_error, second.reason);
        for (final var status : List.of(WebSabrSession.Status.NO_PLAYER_CONTEXT,
                WebSabrSession.Status.MISSING_STATUS, WebSabrSession.Status.URL_PREPARATION_FAILED,
                WebSabrSession.Status.LOGIN_REQUIRED, WebSabrSession.Status.UNPLAYABLE,
                WebSabrSession.Status.PLAYER_ERROR, WebSabrSession.Status.UNKNOWN_STATUS)) {
            final var choice = SabrPlayback.resolve(context, unavailable(status), null, null, null);
            assertNull(choice.source);
            final String report = SabrPlayback.report(context, choice.log);
            assertTrue(report.contains("fallback=sabr_web_" + status.name()
                    .toLowerCase(Locale.ROOT) + "\n"));
            assertTrue(report.contains("extraction=" + status.name() + " selected=direct"));
        }
        enable(false);
        assertEquals(0, SabrPlayback.resolve(context, missing, null, null, null).reason);
    }

    @Test
    public void armedBackgroundTrialIgnoresRecoveryWithoutMutatingTheOriginalItem() {
        SabrLog.reset();
        try {
            final var info = info("Ag==");
            final var trials = new SabrPlayback.AudioTrials();
            final var original = new SinglePlayQueue(info, 69845);
            assertNull(trials.prepare(context, original));
            SabrBatch.armAudio(SabrBatch.AudioMode.C_RATE, false);
            final var trial = trials.prepare(context, original);
            assertNotNull(trial);
            assertNotSame(original, trial);
            assertNotSame(original.getItem(), trial.getItem());
            assertTrue(original.getItem().isSameItem(trial.getItem()));
            assertEquals(69845, original.getItem().getRecoveryPosition());
            assertEquals(PlayQueueItem.RECOVERY_UNSET, trial.getItem().getRecoveryPosition());
            assertTrue(SabrBatch.audioArmed());
            final var live = new StreamInfo(YouTube.getServiceId(), URL, URL,
                    StreamType.LIVE_STREAM, "abcdefghijk", "Fixture", 0);
            assertNull(trials.prepare(context, new SinglePlayQueue(live)));
            original.append(List.of(new PlayQueueItem(info)));
            assertNull(trials.prepare(context, original));
            enable(false);
            assertNull(trials.prepare(context, trial));
        } finally {
            SabrLog.reset();
        }
    }

    @Test
    public void backgroundResolverActivatesOnlyTheArmedAudioTrial() {
        SabrLog.reset();
        try {
            final var data = new PlayerDataSource(context, null);
            final var info = info("Ag==");
            final var player = new AudioPlaybackResolver(context, data);
            final var trials = new SabrPlayback.AudioTrials();
            final var original = new SinglePlayQueue(info, 69845);
            SabrBatch.armAudio(true, true);
            final var queue = trials.prepare(context, original);
            assertNotNull(queue);
            final var source = player.resolve(info);
            trials.bind(queue.getItem(), source);
            final var item = tag(source, info);

            // The previous queue can activate the same video while the new one is loading.
            final var other = player.resolve(info);
            trials.bind(original.getItem(), other);
            final var oldLog = StreamInfoTag.logOf(tag(other, info));
            SabrLog.activate(oldLog);
            assertNull(oldLog.plan());
            assertFalse(oldLog.isAudioTrial());
            assertEquals(69845, original.getItem().getRecoveryPosition());
            assertTrue(SabrBatch.audioArmed());
            assertEquals(0, SabrBatch.size());
            final var log = StreamInfoTag.logOf(item);
            SabrLog.activate(log);
            assertFalse(SabrBatch.audioArmed());
            assertTrue(log.pauseDue(90010));
            SabrLog.activate(null);
            final String result = SabrPlayback.batchReport(context, false);
            assertTrue(result.contains("mode=audio"));
            assertTrue(result.contains("selected=SABR"));
            assertTrue(result.contains("audioProbe targetMs=90000 result=INCOMPLETE"));
            assertTrue(result.contains("trial=B_ELAPSED"));
            assertFalse(result.contains("Ag=="));
        } finally {
            SabrLog.reset();
        }
    }

    @Test
    public void consecutiveAudioTrialsOpenAtZeroAndKeepTheSavedPosition() throws Exception {
        SabrLog.reset();
        try {
            final var trials = new SabrPlayback.AudioTrials();
            final var info = info("Ag==");
            final var original = new SinglePlayQueue(info, 69845);
            SabrBatch.armAudio(SabrBatch.AudioMode.B_ELAPSED, true);
            playSilentTrial(trials, original, info);
            SabrBatch.armAudio(SabrBatch.AudioMode.C_RATE, false);
            playSilentTrial(trials, original, info);

            assertEquals(69845, original.getItem().getRecoveryPosition());
            assertEquals(2, SabrBatch.size());
            final String result = SabrPlayback.batchReport(context, false);
            assertTrue(result.contains("videoVsPreviousAudio=SAME"));
            assertTrue(result.contains("trial=B_ELAPSED trialSpeed=0.5 measuredSpeed=0.5"));
            assertTrue(result.contains("trial=C_RATE trialSpeed=1.0 measuredSpeed=1.0"));
            assertFalse(result.contains(info.getId()));
        } finally {
            SabrLog.reset();
        }
    }

    private void playSilentTrial(final SabrPlayback.AudioTrials trials,
                                 final SinglePlayQueue original, final StreamInfo info)
            throws Exception {
        final var queue = trials.prepare(context, original);
        assertNotNull(queue);
        final var log = new SabrLog(null, true, info.getId());
        final var source = SabrMp4Test.offlineAudioSource(StreamInfoTag.of(info).withLog(log));
        trials.bind(queue.getItem(), source);
        SabrLog.activate(StreamInfoTag.logOf(MediaItemTag.from(source.getMediaItem()).get()));
        assertNotNull(log.plan());
        final var instrumentation = InstrumentationRegistry.getInstrumentation();
        final var reference = new AtomicReference<ExoPlayer>();
        final var failure = new AtomicReference<PlaybackException>();
        final var done = new CountDownLatch(1);
        try {
            instrumentation.runOnMainSync(() -> {
                final var player = new ExoPlayer.Builder(context).build();
                reference.set(player);
                player.addListener(new Player.Listener() {
                    @Override
                    public void onPlayerError(final PlaybackException error) {
                        failure.set(error);
                        done.countDown();
                    }

                    @Override
                    public void onIsPlayingChanged(final boolean playing) {
                        if (playing) {
                            final long position = player.getCurrentPosition();
                            log.speed(player.getPlaybackParameters().speed, position);
                            log.player(SabrLog.Event.PLAYING, position, player.getPlaybackState());
                        }
                    }

                    @Override
                    public void onPlaybackStateChanged(final int state) {
                        if (state == Player.STATE_ENDED) {
                            log.player(SabrLog.Event.ENDED, player.getCurrentPosition(), state);
                            done.countDown();
                        }
                    }
                });
                player.setPlaybackParameters(new PlaybackParameters(log.plan().speed.value));
                player.setMediaSource(source);
                final long resume = queue.getItem().getRecoveryPosition();
                if (resume != PlayQueueItem.RECOVERY_UNSET) {
                    player.seekTo(resume);
                }
                player.prepare();
                player.play();
            });
            assertTrue("Silent trial timed out", done.await(20, TimeUnit.SECONDS));
            if (failure.get() != null) {
                throw new AssertionError("Silent trial failed", failure.get());
            }
            final String report = log.snapshot();
            assertTrue(report.contains("audioStart opens=1 firstOpenMs=0 lastOpenMs=0"));
            assertTrue(report.contains("firstNonzeroOpenMs=-1 firstRequestMs=0"));
            assertTrue(report.contains("initialCalls=1 continuations=1"));
            assertTrue(report.contains("lastMediaEndMs=256 lastMediaCall=2"));
            assertTrue(report.contains("result=INCOMPLETE"));
            assertFalse(report.contains("firstPlayingMs=-1"));
        } finally {
            if (reference.get() != null) {
                instrumentation.runOnMainSync(() -> reference.get().release());
            }
            SabrLog.activate(null);
        }
    }

    @Test
    public void exportsOnlyActivatedTrialsAndInflatesTheLab() {
        SabrLog.reset();
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                final var themed = new android.view.ContextThemeWrapper(context,
                        android.R.style.Theme_Material_Light);
                final var view = LayoutInflater.from(themed).inflate(R.layout.sabr_lab, null);
                final android.widget.Spinner speed = view.findViewById(R.id.sabr_speed);
                assertEquals(SabrBatch.Speed.values().length, speed.getCount());
                assertNotNull(view.findViewById(R.id.sabr_collect));
                assertNotNull(view.findViewById(R.id.sabr_audio_probe));
                assertNotNull(view.findViewById(R.id.sabr_audio_elapsed));
                assertNotNull(view.findViewById(R.id.sabr_audio_rate));
                assertNotNull(view.findViewById(R.id.sabr_audio_half));
            });
            SabrBatch.configure(new SabrBatch.Options(SabrBatch.Speed.NORMAL, true, true, false));
            final var data = new PlayerDataSource(context, null);
            final var info = info("Ag==");
            final var log = StreamInfoTag.logOf(tag(videoPlayer(data).resolve(info), info));
            assertEquals("", SabrPlayback.batchReport(context, true));
            SabrLog.activate(log);
            log.mark(12345);
            final var preload = unavailable(WebSabrSession.Status.NO_CONFIG);
            final var other = SabrPlayback.resolve(context, preload, null, null, null);
            assertFalse(SabrPlayback.batchReport(context, true).contains("extraction=NO_CONFIG"));
            SabrLog.activate(other.log);
            final String batch = SabrPlayback.batchReport(context, true);
            assertTrue(batch.contains("NewPipe SABR batch v1 build="));
            assertTrue(batch.contains("trials=2"));
            assertTrue(batch.contains(" videoKey="));
            assertTrue(batch.contains(" sessionKey="));
            assertFalse(batch.contains("videoKey=unknown"));
            assertTrue(batch.contains("lab MARK"));
            assertTrue(batch.contains("extraction=NO_CONFIG"));
            assertFalse(batch.contains("Ag=="));
            assertFalse(batch.contains("AQ=="));
            assertFalse(batch.contains("abcdefghijk"));
            assertFalse(batch.contains("https://"));
            assertFalse(SabrPlayback.batchReport(context, false).contains("lab MARK"));
            enable(false);
            assertEquals("", SabrPlayback.batchReport(context, true));
        } finally {
            SabrLog.reset();
        }
    }

    @Test
    public void exportsOnlyTheActiveItemWithoutIdentifiersOrCredentials() {
        final var data = new PlayerDataSource(context, null);
        final var info = info("Ag==");
        final var active = tag(videoPlayer(data).resolve(info), info);
        final var log = StreamInfoTag.logOf(active);
        assertNotNull(log);
        assertSame(log, StreamInfoTag.logOf(active.withExtras(new Object())));
        SabrLog.activate(log);
        final var missing = unavailable(WebSabrSession.Status.NO_CONFIG);
        final var other = SabrPlayback.resolve(context, missing, null, null, null);
        assertSame(log, SabrLog.latest());
        final String report = SabrPlayback.report(context, log);
        assertTrue(report.contains("selected=SABR"));
        assertFalse(report.contains("Ag=="));
        assertFalse(report.contains("AQ=="));
        assertFalse(report.contains("abcdefghijk"));
        assertFalse(report.contains("http"));
        final String fallback = SabrPlayback.report(context, other.log);
        assertTrue(fallback.contains("fallback=sabr_web_no_config"));
        assertTrue(fallback.contains("extraction=NO_CONFIG"));
        assertTrue(fallback.contains("selected=direct"));
        SabrLog.reset();
        assertNull(StreamInfoTag.logOf(active));
        enable(false);
        assertNull(SabrPlayback.resolve(context, missing, null, null, null).log);
    }

    @Test
    public void describesPreparationFailureBeforeAnyMediaRequest() {
        final var report = new WebSabrSession.Report(WebSabrSession.Status.URL_PREPARATION_FAILED,
                WebSabrSession.Preparation.PLAYER_FUNCTION_EXECUTION, 731, 16);
        final var info = new StreamInfo(YouTube.getServiceId(), URL, URL, StreamType.VIDEO_STREAM,
                "abcdefghijk", "Fixture", 0) {
            @Override
            public WebSabrSession.Report getStreamDiagnostics() {
                return report;
            }
        };
        info.setStreams(List.of(directVideo()));
        final var player = videoPlayer(new PlayerDataSource(context, null));
        final var item = player.resolve(info).getMediaItem();
        assertEquals(URL, item.localConfiguration.uri.toString());
        final var log = StreamInfoTag.logOf(MediaItemTag.from(item).get());
        log.snapshotPlayer(5502, 3, 12000, true, true, false);
        final String text = SabrPlayback.report(context, log);
        assertTrue(text.contains("fallback=sabr_web_url_preparation_failed"));
        assertTrue(text.contains("selected=direct initial=direct requests=0 denied403=0"));
        assertTrue(text.contains("extractor WEB webMs=731 "
                + "preparation=PLAYER_FUNCTION_EXECUTION prepareMs=16"));
        assertTrue(text.contains("DIRECT_OPTIONS audio=0 muxed=1 videoOnly=0"));
        assertTrue(text.contains("DIRECT_RESOLVE"));
        assertTrue(text.contains("bufferedMs=12000 playWhenReady=true playing=true loading=false"));
        assertFalse(text.contains("abcdefghijk"));
        assertFalse(text.contains(URL));
    }

    private static UriMuxedStream directVideo() {
        final var muxedVideo = new BaseVideoStreamImpl(null, null, null, false,
                VideoMediaFormat.MP4, BaseVideoStream.ProjectionType.RECTANGULAR,
                null, 1280, 720, 30, "avc1.4d401f", false);
        return new UriMuxedStream("primary", null, null,
                List.of(muxedVideo), null, null, null,
                endpoint(HttpDeliverySource.HttpMethod.GET), StreamingProtocol.PROGRESSIVE);
    }

    @Test
    public void recoversOnlyTheDeniedQueueEntryAndKeepsItsLog() {
        final var data = new PlayerDataSource(context, null);
        final var player = videoPlayer(data);
        final var info = info("Ag==");
        info.setStreams(List.of(info.getStreams().get(0), directVideo()));
        final var item = new PlayQueueItem(info);
        final var other = new PlayQueueItem(info);
        final var recovery = new SabrPlayback.Recovery();
        final var active = tag(player.resolve(info), info);
        final var log = StreamInfoTag.logOf(active);
        final var denial = new SabrDataSource.ForbiddenException(log);
        assertFalse(recovery.claim(other, tag(player.resolve(info), info), denial, 0));
        final var secondTrack = new SabrDataSource.ForbiddenException(log);
        assertFalse(secondTrack.alreadyRecovered());
        assertTrue(recovery.claim(item, active, denial, 5307));
        assertTrue(secondTrack.alreadyRecovered());
        assertFalse(recovery.claim(item, active, denial, 5307));
        assertNull(recovery.forItem(other));

        final var direct = player.resolve(info, recovery.forItem(item));
        final var directTag = MediaItemTag.from(direct.getMediaItem()).get();
        assertSame(log, StreamInfoTag.logOf(directTag));
        assertEquals(R.string.sabr_media_denied,
                directTag.getMaybeQuality().get().getSabrFallback());
        assertEquals(URL, direct.getMediaItem().localConfiguration.uri.toString());
        final var report = SabrPlayback.report(context, log);
        assertTrue(report.contains("selected=direct"));
        assertTrue(report.startsWith("NewPipe SABR log v4 "));
        assertTrue(report.contains("selected=direct initial=SABR"));
        assertTrue(report.contains("DIRECT_OPTIONS audio=0 muxed=1 videoOnly=0"));
        assertTrue(report.contains("DIRECT_FALLBACK posMs=5307 code=403"));
        assertTrue(report.contains("DIRECT_RESOLVE"));
        assertNotNull(tag(player.resolve(info, recovery.forItem(other)), info));
        SabrLog.reset();
        assertNull(recovery.forItem(item));
    }

    @Test
    public void recoversIncompleteStartupResponseWithoutReportingADenial() {
        final var data = new PlayerDataSource(context, null);
        final var player = videoPlayer(data);
        final var info = info("Ag==");
        info.setStreams(List.of(info.getStreams().get(0), directVideo()));
        final var item = new PlayQueueItem(info);
        final var active = tag(player.resolve(info), info);
        final var log = StreamInfoTag.logOf(active);
        final var recovery = new SabrPlayback.Recovery();
        final var incomplete = new SabrDataSource.IncompleteTrackException(log);
        assertTrue(recovery.claim(item, active, incomplete, 0));
        assertTrue(incomplete.alreadyRecovered());
        assertFalse(recovery.claim(item, active, incomplete, 0));
        final var direct = player.resolve(info, recovery.forItem(item));
        final var directTag = MediaItemTag.from(direct.getMediaItem()).get();
        assertSame(log, StreamInfoTag.logOf(directTag));
        assertEquals(R.string.sabr_media_incomplete,
                directTag.getMaybeQuality().get().getSabrFallback());
        assertEquals(URL, direct.getMediaItem().localConfiguration.uri.toString());
        final var report = SabrPlayback.report(context, log);
        assertTrue(report.contains("fallback=sabr_media_incomplete"));
        assertTrue(report.contains("DIRECT_FALLBACK posMs=0 code=200"));
        assertTrue(report.contains("denied403=0"));
    }

    @Test
    public void refusesFallbackWithoutADirectSourceOrAfterReady() {
        final var info = info("Ag==");
        final var player = videoPlayer(new PlayerDataSource(context, null));
        final var item = new PlayQueueItem(info);
        final var recovery = new SabrPlayback.Recovery();
        final var active = tag(player.resolve(info), info);
        final var log = StreamInfoTag.logOf(active);
        final var denial = new SabrDataSource.ForbiddenException(log);
        assertFalse(recovery.claim(item, active, denial, 0));
        info.setStreams(List.of(info.getStreams().get(0), directVideo()));
        log.player(SabrLog.Event.READY, 0, 3);
        assertFalse(recovery.claim(item, active, denial, 1000));
        assertTrue(log.snapshot().contains("RECOVERY_UNAVAILABLE"));
        assertTrue(log.snapshot().contains("RECOVERY_TOO_LATE"));
        assertNull(recovery.forItem(item));
    }

    @Test
    public void showsTheActualFallbackWithoutChangingQualityIndices() {
        final var data = new PlayerDataSource(context, null);
        final var player = videoPlayer(data);
        final var info = info("Ag==");
        final var manifest = (YoutubeSabrStream) info.getStreams().get(0);
        final var direct = directVideo();
        info.setStreams(List.of(direct));
        final var directTag = MediaItemTag.from(player.resolve(info).getMediaItem()).get();
        assertEquals(R.string.sabr_no_session,
                directTag.getMaybeQuality().get().getSabrFallback());

        info.setStreams(List.of(direct, manifest));
        player.setPlaybackQuality("1080p");
        final var unavailable = MediaItemTag.from(player.resolve(info).getMediaItem()).get();
        assertEquals(R.string.sabr_resolution,
                unavailable.getMaybeQuality().get().getSabrFallback());
        player.setPlaybackQuality(null);
        final var active = tag(player.resolve(info), info);

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            final var menu = new PopupMenu(context, new View(context)).getMenu();
            VideoQualityMenu.populate(menu, 69, directTag, true);
            assertEquals(2, menu.size());
            assertFalse(menu.getItem(0).isEnabled());
            assertEquals(context.getString(R.string.sabr_no_session), menu.getItem(0).getTitle());
            assertEquals(0, menu.getItem(1).getItemId());
            assertEquals(69, menu.getItem(1).getGroupId());
            VideoQualityMenu.populate(menu, 69, unavailable, true);
            assertEquals(context.getString(R.string.sabr_resolution), menu.getItem(0).getTitle());
            VideoQualityMenu.populate(menu, 69, active, true);
            assertEquals(1, menu.size());
            assertTrue(menu.getItem(0).getTitle().toString().startsWith("SABR "));
            VideoQualityMenu.populate(menu, 69, directTag, false);
            assertEquals(1, menu.size());
            assertTrue(menu.getItem(0).isEnabled());
        });
    }

    @Test
    public void resolvesWebInBothPlayersAndPreservesQueueMetadata() {
        final StreamInfo info = info("Ag==");
        final var data = new PlayerDataSource(context, null);
        final var player = videoPlayer(data);
        enable(false);
        assertNull(player.resolve(info));
        enable(true);
        final var selection = tag(player.resolve(info), info);
        assertEquals("720p", selection.getMaybeQuality().get().getSelectedVideoStream()
                .getResolution());
        assertFalse(tag(new AudioPlaybackResolver(context, data).resolve(info), info)
                .getMaybeQuality().isPresent());
        player.setPlaybackQuality("1080p");
        assertNull(player.resolve(info));
        assertTrue(StreamCatalog.direct(info).getAudioStreams().isEmpty());
        assertTrue(StreamCatalog.direct(info).getVideoOnlyStreams().isEmpty());
    }

    private static UriAudioStream directAudio() {
        return new UriAudioStream("primary", null, null, false,
                AudioMediaFormat.M4A, 96000, 44100, 2, null, false, "mp4a.40.2",
                endpoint(HttpDeliverySource.HttpMethod.GET), StreamingProtocol.PROGRESSIVE);
    }

    @Test
    public void recoversAudioAfterOpeningDenial() {
        final var info = info("Ag==");
        info.setStreams(List.of(info.getStreams().get(0), directAudio()));
        final var item = new PlayQueueItem(info);
        final var player = new AudioPlaybackResolver(context, new PlayerDataSource(context, null));
        final var active = tag(player.resolve(info), info);
        final var log = StreamInfoTag.logOf(active);
        final var recovery = new SabrPlayback.Recovery();
        assertTrue(recovery.claim(item, active, new SabrDataSource.ForbiddenException(log), 0));
        final var direct = player.resolve(info, recovery.forItem(item)).getMediaItem();
        assertEquals(URL, direct.localConfiguration.uri.toString());
        assertSame(log, StreamInfoTag.logOf(MediaItemTag.from(direct).get()));
    }

    @Test
    public void fallsBackBeforePlaybackWhenWebSessionIsIncomplete() {
        final StreamInfo info = info(null);
        info.setStreams(List.of(info.getStreams().get(0), directAudio()));
        final var player = new AudioPlaybackResolver(context, new PlayerDataSource(context, null));
        final MediaSource source = player.resolve(info);
        assertNotNull(source);
        assertEquals(URL, source.getMediaItem().localConfiguration.uri.toString());
        assertEquals(1, StreamCatalog.direct(info).getAudioStreams().size());
    }
}

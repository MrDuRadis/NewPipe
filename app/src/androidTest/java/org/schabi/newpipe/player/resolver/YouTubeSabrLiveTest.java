// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.resolver;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.ImageFormat;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.decoder.DecoderCounters;
import com.google.android.exoplayer2.source.MediaSource;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException;
import org.schabi.newpipe.extractor.exceptions.HttpResponseException;
import org.schabi.newpipe.extractor.exceptions.PaidContentException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.PrivateContentException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.player.datasource.sabr.SabrDataSource;
import org.schabi.newpipe.player.datasource.sabr.SabrLog;
import org.schabi.newpipe.player.datasource.sabr.SabrMp4Test;
import org.schabi.newpipe.player.stream.VideoStream;
import org.schabi.newpipe.util.ListHelper;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLException;

/** The live path is only entered for an explicit, validated instrumentation request. */
@RunWith(AndroidJUnit4.class)
public final class YouTubeSabrLiveTest implements Player.Listener {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private final AtomicInteger frames = new AtomicInteger();
    private ExoPlayer player;
    private SabrLog log;
    private long positionMs;
    private long targetMs = 4000;
    private int priorAudio = -1;
    private int priorFrames;
    private boolean started;
    private volatile String result;

    @Test
    public void continuousPlayback() {
        final Bundle args = InstrumentationRegistry.getArguments();
        final String mode = args.getString("sabrProbeMode", "");
        Assume.assumeFalse("Dedicated manual probe only", mode.isEmpty());
        final String id = args.getString("sabrVideoId", "");
        final boolean live = "live".equals(mode);
        if (live ? !id.matches("[A-Za-z0-9_-]{11}") : !"offline".equals(mode) || !id.isEmpty()) {
            throw new AssertionError("Invalid probe configuration");
        }
        final var prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final String key = context.getString(R.string.web_sabr_key);
        final boolean present = prefs.contains(key);
        final boolean previous = prefs.getBoolean(key, false);
        try {
            prefs.edit().putBoolean(key, true).apply();
            final MediaSource source;
            if (live) {
                targetMs = 90000;
                source = resolve(id);
            } else {
                log = new SabrLog(null, false);
                source = SabrMp4Test.offlineProbeSource(log);
            }
            if (source != null) {
                play(source, live);
            }
        } catch (final Exception error) {
            // Do not export URLs, identifiers, exception text or response bodies.
            result = error instanceof IOException ? "IO_ERROR" : "PROBE_ERROR";
        } finally {
            if (present) {
                prefs.edit().putBoolean(key, previous).apply();
            } else {
                prefs.edit().remove(key).apply();
            }
        }
        if (result == null) {
            result = "NO_RESULT";
        }
        // Recheck after release. A terminal response can arrive while the final
        // samples are being rendered, even if the player has not errored yet.
        final var evidence = log == null ? null : log.protectionReport();
        if (evidence != null && evidence.required()) {
            result = "ATTESTATION_REQUIRED";
        } else if ("PASS".equals(result)) {
            if (log == null || !log.enabled() || log.fallback() != 0) {
                result = "NO_SABR";
            } else if (evidence.denied403() > 0) {
                result = "HTTP_403";
            } else if (!evidence.confirmedThrough(targetMs)) {
                result = "PROTECTION_UNCONFIRMED";
            }
        }
        final Bundle report = new Bundle();
        report.putString("sabrProbe", mode + " " + result + " positionMs=" + positionMs
                + " targetMs=" + targetMs
                + " audio=" + (evidence == null ? "UNSEEN" : evidence.audio())
                + " video=" + (evidence == null ? "UNSEEN" : evidence.video()));
        instrumentation.sendStatus(2, report);
        if (!"PASS".equals(result)) {
            throw new AssertionError("SABR probe " + result);
        }
    }

    // StreamInfo may wrap a specific provider failure in ContentNotAvailableException.
    // Read types only. Exception messages may contain URLs or session identifiers.
    static String extractionFailure(final Throwable error) {
        String fallback = "EXTRACTION_FAILED";
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 8; depth++) {
            if (cause instanceof SignInConfirmNotBotException) {
                return "EXTRACTION_SIGN_IN_VERIFICATION";
            } else if (cause instanceof ReCaptchaException) {
                return "EXTRACTION_CAPTCHA";
            } else if (cause instanceof GeographicRestrictionException) {
                return "EXTRACTION_REGION";
            } else if (cause instanceof AgeRestrictedContentException) {
                return "EXTRACTION_AGE";
            } else if (cause instanceof PrivateContentException) {
                return "EXTRACTION_PRIVATE";
            } else if (cause instanceof PaidContentException) {
                return "EXTRACTION_PAID";
            } else if (cause instanceof HttpResponseException) {
                return "EXTRACTION_HTTP";
            } else if (cause instanceof SocketTimeoutException) {
                return "EXTRACTION_TIMEOUT";
            } else if (cause instanceof UnknownHostException) {
                return "EXTRACTION_DNS";
            } else if (cause instanceof SSLException) {
                return "EXTRACTION_TLS";
            } else if (cause instanceof IOException) {
                fallback = "EXTRACTION_IO";
            } else if (cause instanceof StreamInfo.StreamExtractException) {
                fallback = "EXTRACTION_STREAMS";
            } else if (cause instanceof ContentNotAvailableException) {
                // A subclass of ParsingException. A nested cause can still be more specific.
                fallback = "EXTRACTION_UNAVAILABLE";
            } else if (cause instanceof ParsingException) {
                fallback = "EXTRACTION_PARSING";
            }
            cause = cause.getCause();
        }
        return fallback;
    }

    static String extractionFailure(final Throwable error,
                                    final StreamExtractor.StreamDiagnostics diagnostics) {
        final String category = extractionFailure(error);
        if (diagnostics instanceof WebSabrSession.Report report
                && ("EXTRACTION_PARSING".equals(category)
                || "EXTRACTION_UNAVAILABLE".equals(category))) {
            return category + (report.webMs() < 0 ? "_BEFORE_WEB"
                    : "_WEB_" + report.status().name());
        }
        return category;
    }

    private MediaSource resolve(final String id) {
        final StreamInfo info;
        StreamExtractor extractor = null;
        try {
            extractor = ServiceList.YouTube.getStreamExtractor(
                    "https://www.youtube.com/watch?v=" + id);
            info = StreamInfo.getInfo(extractor);
        } catch (final Exception error) {
            // Read only the state of this same attempt. Do not fetch the page again.
            result = extractionFailure(error,
                    extractor == null ? null : extractor.getStreamDiagnostics());
            return null;
        }
        if (!id.equals(info.getId()) || info.getStreamType() != StreamType.VIDEO_STREAM
                || info.getDuration() < 120) {
            result = "INVALID_FIXTURE";
            return null;
        }
        // Preserve the short fixture contract and exercise two minutes when possible.
        if (info.getDuration() >= 125) {
            targetMs = 121000;
        }
        final var choice = SabrPlayback.resolve(context, info, null,
                new VideoPlaybackResolver.QualityResolver() {
                    @Override
                    public int getDefaultResolutionIndex(final List<VideoStream> videos) {
                        return ListHelper.getDefaultResolutionIndex(context, videos);
                    }

                    @Override
                    public int getOverrideResolutionIndex(final List<VideoStream> videos,
                                                          final String resolution) {
                        return ListHelper.getResolutionIndex(context, videos, resolution);
                    }
                }, null);
        log = choice.log;
        if (choice.source == null || choice.reason != 0 || log == null || log.fallback() != 0) {
            result = info.getStreamDiagnostics() instanceof WebSabrSession.Report report
                    ? "NO_SABR_" + report.status().name() : "NO_SABR";
            return null;
        }
        // Never hand the test a direct media source or a fallback resolver.
        return choice.source;
    }

    private void play(final MediaSource source, final boolean live) {
        final long deadline = SystemClock.elapsedRealtime() + targetMs + 60000;
        // A real decoder output surface, drained without copying or storing any frames.
        final HandlerThread drain = new HandlerThread("SabrFrameDrain");
        drain.start();
        final int width = live ? 640 : 64;
        final int height = live ? 360 : 64;
        try (ImageReader sink = ImageReader.newInstance(width, height, ImageFormat.PRIVATE, 4)) {
            sink.setOnImageAvailableListener(reader -> {
                try (var image = reader.acquireLatestImage()) {
                    if (image != null) {
                        frames.incrementAndGet();
                    }
                }
            }, new Handler(drain.getLooper()));
            try {
                instrumentation.runOnMainSync(() -> {
                    player = new ExoPlayer.Builder(context).build();
                    player.setVideoSurface(sink.getSurface());
                    player.setVolume(0);
                    player.addListener(this);
                    player.setMediaSource(source);
                    player.prepare();
                    player.play();
                });
                while (result == null && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(250);
                    instrumentation.runOnMainSync(this::sample);
                }
            } finally {
                instrumentation.runOnMainSync(() -> {
                    if (player != null) {
                        player.removeListener(this);
                        player.release();
                    }
                    sink.setOnImageAvailableListener(null, null);
                });
                drain.quitSafely();
                try {
                    drain.join(2000);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        } finally {
            drain.quitSafely();
        }
        if (result == null) {
            result = started ? "PLAYBACK_TIMEOUT" : "STARTUP_TIMEOUT";
        }
    }

    private void sample() {
        positionMs = player.getCurrentPosition();
        if (result != null) {
            return;
        }
        if (log != null) {
            final var evidence = log.protectionReport();
            if (log.fallback() != 0) {
                result = "DIRECT_FALLBACK";
            } else if (evidence.required()) {
                result = "ATTESTATION_REQUIRED";
            } else if (evidence.denied403() > 0) {
                result = "HTTP_403";
            }
        }
        if (result != null || !player.isPlaying()) {
            return;
        }
        final DecoderCounters audio = player.getAudioDecoderCounters();
        if (audio == null) {
            return;
        }
        audio.ensureUpdated();
        if (positionMs >= targetMs - 2000 && priorAudio == -1) {
            priorAudio = audio.renderedOutputBufferCount;
            priorFrames = frames.get();
        }
        if (positionMs >= targetMs) {
            final var tracks = player.getCurrentTracks();
            result = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                    && tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                    && audio.renderedOutputBufferCount > priorAudio && frames.get() > priorFrames
                    ? "PASS" : "TRACK_STALLED";
        }
    }

    @Override
    public void onPlaybackStateChanged(final int state) {
        if (result != null) {
            return;
        }
        if (state == Player.STATE_READY) {
            started = true;
        } else if (started && state == Player.STATE_BUFFERING) {
            result = "REBUFFERED";
        } else if (state == Player.STATE_ENDED) {
            result = "EARLY_END";
        }
    }

    @Override
    public void onPlayerError(final PlaybackException error) {
        final var failure = SabrDataSource.ResponseFailure.find(error);
        if (failure instanceof SabrDataSource.ProtectionFailure protection) {
            result = protection.isAttestationRequired()
                    ? "ATTESTATION_REQUIRED" : "PROTECTION_UNCONFIRMED";
        } else if (failure instanceof SabrDataSource.ForbiddenException) {
            result = "HTTP_403";
        } else {
            result = "PLAYER_ERROR_" + error.errorCode;
        }
    }
}

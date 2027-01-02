// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.resolver;

import android.content.Context;
import android.os.Build;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.preference.PreferenceManager;

import com.google.android.exoplayer2.source.MediaSource;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.services.youtube.extractors.WebSabrSession;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseAudioStream;
import org.schabi.newpipe.extractor.stream.interfaces.base.BaseVideoStream;
import org.schabi.newpipe.player.datasource.sabr.SabrBatch;
import org.schabi.newpipe.player.datasource.sabr.SabrDataSource;
import org.schabi.newpipe.player.datasource.sabr.SabrExtractorAdapter;
import org.schabi.newpipe.player.datasource.sabr.SabrLog;
import org.schabi.newpipe.player.mediaitem.MediaItemTag;
import org.schabi.newpipe.player.mediaitem.StreamInfoTag;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.player.playqueue.SinglePlayQueue;
import org.schabi.newpipe.player.stream.StreamCatalog;
import org.schabi.newpipe.util.ListHelper;
import org.schabi.newpipe.util.external_communication.ShareUtils;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.WeakHashMap;

/** Select a WEB source or a separately available direct source for this queue item. */
public final class SabrPlayback {
    private SabrPlayback() { }

    public static boolean isEnabled(final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(context.getString(R.string.web_sabr_key), false);
    }

    // One selector per player. A different queue entry for the same URL is not the trial.
    public static final class AudioTrials {
        private WeakReference<PlayQueueItem> target = new WeakReference<>(null);
        @Nullable private SabrBatch.AudioLaunch launch;

        @Nullable
        public synchronized SinglePlayQueue prepare(final Context context, final PlayQueue queue) {
            if (!SabrBatch.audioArmed() || !(queue instanceof SinglePlayQueue)
                    || queue.size() != 1 || !isEnabled(context)) {
                return null;
            }
            final PlayQueueItem item = queue.getItem();
            if (item == null || item.getServiceId() != ServiceList.YouTube.getServiceId()
                    || item.getStreamType() != StreamType.VIDEO_STREAM) {
                return null;
            }
            launch = SabrBatch.selectAudio();
            if (launch == null) {
                return null;
            }
            final var fresh = item.copyWithoutRecovery();
            target = new WeakReference<>(fresh);
            return new SinglePlayQueue(fresh);
        }

        public synchronized void bind(final PlayQueueItem item,
                                      @Nullable final MediaSource source) {
            if (launch != null && item == target.get() && source != null) {
                MediaItemTag.from(source.getMediaItem()).map(StreamInfoTag::logOf)
                        .ifPresent(launch::bind);
            }
        }
    }

    private static String build(final Context context) {
        final String pkg = context.getPackageName();
        final String suffix = pkg.substring(pkg.lastIndexOf('.') + 1);
        return suffix.matches("b[0-9]+a[0-9]+") ? suffix : "local";
    }

    public static String batchReport(final Context context, final boolean detailed) {
        if (!isEnabled(context)) {
            return "";
        }
        final String body = SabrBatch.export(detailed);
        return body.isEmpty() ? "" : "NewPipe SABR batch v1 build=" + build(context)
                + " api=" + Build.VERSION.SDK_INT + "\n" + body;
    }

    static String report(final Context context, final SabrLog log) {
        final String reason = log.fallback() == 0 ? "none"
                : context.getResources().getResourceEntryName(log.fallback());
        return "NewPipe SABR log v4 build=" + build(context) + " api=" + Build.VERSION.SDK_INT
                + " fallback=" + reason + "\n" + log.snapshot();
    }

    public static void copyLog(final Context context, @Nullable final SabrLog log) {
        if (log == null || !log.enabled() || !isEnabled(context)) {
            Toast.makeText(context, R.string.sabr_log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        ShareUtils.copyToClipboard(context, report(context, log));
    }

    // Queue items use identity equality. Never downgrade another copy of the same video.
    public static final class Recovery {
        private final WeakHashMap<PlayQueueItem, SabrLog> direct = new WeakHashMap<>();

        public synchronized boolean claim(final PlayQueueItem item,
                                          @Nullable final MediaItemTag tag,
                                          final SabrDataSource.ResponseFailure failure,
                                          final long positionMs) {
            final SabrLog log = StreamInfoTag.logOf(tag);
            if (tag == null || log == null || !failure.isOpeningOf(log)
                    || forItem(item) != null || tag.getMaybeStreamInfo().isEmpty()) {
                return false;
            }
            final var catalog = StreamCatalog.direct(tag.getMaybeStreamInfo().get());
            log.sources(catalog.getAudioStreams().size(), catalog.getVideoStreams().size(),
                    catalog.getVideoOnlyStreams().size());
            final int code = failure.responseCode();
            final int reason = failure instanceof SabrDataSource.ForbiddenException
                    ? R.string.sabr_media_denied : R.string.sabr_media_incomplete;
            if (catalog.getAudioStreams().isEmpty() && catalog.getVideoStreams().isEmpty()) {
                log.player(SabrLog.Event.RECOVERY_UNAVAILABLE, positionMs, code);
                return false;
            }
            if (!log.useDirectOnStartup(reason, positionMs, code)) {
                log.player(SabrLog.Event.RECOVERY_TOO_LATE, positionMs, code);
                return false;
            }
            direct.put(item, log);
            return true;
        }

        @Nullable
        public synchronized SabrLog forItem(final PlayQueueItem item) {
            final SabrLog log = direct.get(item);
            return log != null && log.enabled() ? log : null;
        }
    }

    // Keep the result with its item. A shared last-error field would race playlist preloading.
    static final class Selection {
        @Nullable final MediaSource source;
        @StringRes final int reason;
        @Nullable final SabrLog log;

        void resolvingDirect(final StreamCatalog catalog) {
            if (log != null) {
                if (reason != R.string.sabr_media_denied
                        && reason != R.string.sabr_media_incomplete) {
                    log.sources(catalog.getAudioStreams().size(), catalog.getVideoStreams().size(),
                            catalog.getVideoOnlyStreams().size());
                }
                log.player(SabrLog.Event.DIRECT_RESOLVE, -1, 0);
            }
        }

        static Selection direct(final SabrLog log) {
            return new Selection(null, log.fallback(), log);
        }

        private Selection(@Nullable final MediaSource source, @StringRes final int reason) {
            this(source, reason, null);
        }

        private Selection(@Nullable final MediaSource source, @StringRes final int reason,
                          @Nullable final SabrLog log) {
            this.log = log;
            this.source = source;
            this.reason = reason;
        }
    }

    @Nullable
    private static WebSabrSession.Status outcome(final StreamInfo info) {
        final var value = info.getStreamDiagnostics();
        if (value instanceof WebSabrSession.Report report) {
            return report.status();
        }
        return value instanceof WebSabrSession.Status status ? status : null;
    }

    @StringRes
    private static int sessionFallback(final StreamInfo info) {
        final var status = outcome(info);
        if (status == null) {
            return R.string.sabr_no_session;
        }
        return switch (status) {
            case NO_PROVIDER -> R.string.sabr_web_no_provider;
            case PROVIDER_UNAVAILABLE -> R.string.sabr_web_provider_unavailable;
            case PROVIDER_ERROR -> R.string.sabr_web_provider_error;
            case INCOMPLETE_TOKENS -> R.string.sabr_web_incomplete_tokens;
            case NO_PLAYER_CONTEXT -> R.string.sabr_web_no_player_context;
            case REQUEST_FAILED -> R.string.sabr_web_request_failed;
            case HTTP_ERROR -> R.string.sabr_web_http_error;
            case MISSING_STATUS -> R.string.sabr_web_missing_status;
            case UNKNOWN_STATUS -> R.string.sabr_web_unknown_status;
            case LOGIN_REQUIRED -> R.string.sabr_web_login_required;
            case LOGIN_REQUIRED_VERIFICATION -> R.string.sabr_web_login_required_verification;
            case CONTENT_CHECK_REQUIRED -> R.string.sabr_web_content_check_required;
            case AGE_CHECK_REQUIRED -> R.string.sabr_web_age_check_required;
            case LIVE_STREAM_OFFLINE -> R.string.sabr_web_live_stream_offline;
            case UNPLAYABLE -> R.string.sabr_web_unplayable;
            case UNPLAYABLE_CLIENT -> R.string.sabr_web_unplayable_client;
            case UNPLAYABLE_REGION -> R.string.sabr_web_unplayable_region;
            case UNPLAYABLE_TRY_LATER -> R.string.sabr_web_unplayable_try_later;
            case PLAYER_ERROR -> R.string.sabr_web_player_error;
            case WRONG_VIDEO -> R.string.sabr_web_wrong_video;
            case NO_ENDPOINT -> R.string.sabr_web_no_endpoint;
            case NO_CONFIG -> R.string.sabr_web_no_config;
            case NO_FORMATS -> R.string.sabr_web_no_formats;
            case INVALID_ENDPOINT -> R.string.sabr_web_invalid_endpoint;
            case NO_AUDIO -> R.string.sabr_web_no_audio;
            case FORMAT_ERROR -> R.string.sabr_web_format_error;
            case AVAILABLE, URL_PREPARED -> R.string.sabr_web_available;
            case URL_PREPARATION_FAILED -> R.string.sabr_web_url_preparation_failed;
            case NOT_REQUESTED -> R.string.sabr_web_not_requested;
            case EXPIRED -> R.string.sabr_expired;
        };
    }

    static Selection resolve(final Context context, final StreamInfo info,
                               @Nullable final String language,
                               @Nullable final VideoPlaybackResolver.QualityResolver quality,
                               @Nullable final String resolution) {
        if (info.getServiceId() != ServiceList.YouTube.getServiceId() || !isEnabled(context)) {
            return new Selection(null, 0);
        }
        final SabrLog log = new SabrLog(outcome(info), quality == null, info.getId());
        if (info.getStreamDiagnostics() instanceof WebSabrSession.Report report) {
            log.extraction(report);
        }
        final Selection result = select(context, info, language, quality, resolution, log);
        log.selected(result.reason);
        return new Selection(result.source, result.reason, log);
    }

    private static Selection select(final Context context, final StreamInfo info,
                                    @Nullable final String language,
                                    @Nullable final VideoPlaybackResolver.QualityResolver quality,
                                    @Nullable final String resolution, final SabrLog log) {
        if (info.getStreamType() != StreamType.VIDEO_STREAM) {
            return new Selection(null, R.string.sabr_not_vod);
        }
        final StreamCatalog web = StreamCatalog.web(info);
        if (web.getManifest() == null) {
            return new Selection(null, sessionFallback(info));
        }
        if (web.getAudioStreams().isEmpty()) {
            return new Selection(null, R.string.sabr_no_audio);
        }
        final var audio = ListHelper.getFilteredAudioStreams(context, web.getAudioStreams());
        final int sound = ListHelper.getAudioFormatIndex(context, audio, language);
        if (sound < 0 || sound >= audio.size() || (language != null
                && !language.equals(audio.get(sound).getAudioTrackId()))) {
            return new Selection(null, R.string.sabr_language);
        }
        final var track = (BaseAudioStream) audio.get(sound).getTrack();
        try {
            if (quality == null) {
                final MediaSource source = SabrExtractorAdapter.mediaSource(info, web.getManifest(),
                        track, null, StreamInfoTag.of(info, audio, sound).withLog(log), log);
                return new Selection(source, 0);
            }
            final var video = ListHelper.getSortedStreamVideosList(context, List.of(),
                    ListHelper.getPlayableStreams(web.getVideoOnlyStreams(), info.getServiceId()),
                    false, true);
            if (video.isEmpty()) {
                return new Selection(null, web.getVideoOnlyStreams().isEmpty()
                        ? R.string.sabr_no_video : R.string.sabr_video_filtered);
            }
            final int picture = resolution == null ? quality.getDefaultResolutionIndex(video)
                    : quality.getOverrideResolutionIndex(video, resolution);
            if (picture < 0 || picture >= video.size() || (resolution != null
                    && !resolution.equals(video.get(picture).getResolution()))) {
                return new Selection(null, R.string.sabr_resolution);
            }
            final MediaSource source = SabrExtractorAdapter.mediaSource(info, web.getManifest(),
                    track, (BaseVideoStream) video.get(picture).getTrack(),
                    StreamInfoTag.of(info, video, picture, audio, sound).withLog(log), log);
            return new Selection(source, 0);
        } catch (final SabrDataSource.ExpiredSessionException expired) {
            return new Selection(null, R.string.sabr_expired);
        } catch (final IOException | IllegalArgumentException invalidSelection) {
            // No media was requested. Let the caller try the independent URI streams.
            return new Selection(null, R.string.sabr_invalid);
        }
    }
}

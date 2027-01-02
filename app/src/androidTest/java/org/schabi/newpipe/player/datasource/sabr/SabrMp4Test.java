/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.util.Base64;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.Tracks;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.extractor.DefaultExtractorInput;
import com.google.android.exoplayer2.extractor.Extractor;
import com.google.android.exoplayer2.extractor.ExtractorOutput;
import com.google.android.exoplayer2.extractor.PositionHolder;
import com.google.android.exoplayer2.extractor.SeekMap;
import com.google.android.exoplayer2.extractor.TrackOutput;
import com.google.android.exoplayer2.extractor.mp4.FragmentedMp4Extractor;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.SampleQueue;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.DefaultAllocator;
import com.google.android.exoplayer2.util.MimeTypes;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics;
import org.schabi.newpipe.player.mediaitem.StreamInfoTag;

import com.google.protobuf.CodedInputStream;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

/** Exercise real fMP4 demuxing on Android without contacting the media server. */
@RunWith(AndroidJUnit4.class)
public final class SabrMp4Test {
    // Eight 32 ms AAC samples of generated silence, including encoder priming.
    // ffmpeg -f lavfi -i anullsrc=r=32000:cl=mono -t 0.224 -c:a aac -flags:a +bitexact
    //   -fflags +bitexact -movflags +empty_moov+default_base_moof+skip_trailer
    //   -frag_duration 128000 -f mp4 silent.mp4
    private static final String SILENCE =
            "AAAAHGZ0eXBpc281AAACAGlzbzVpc282bXA0MQAAAphtb292AAAAbG12aGQAAAAAAAAAAAAA"
                    + "AAAAAAPoAAAAAAABAAABAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAA"
                    + "AAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAAABv3RyYWsAAABcdGtoZAAA"
                    + "AAMAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAQEAAAAAAQAAAAAAAAAAAAAAAAAA"
                    + "AAEAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAVttZGlhAAAAIG1kaGQAAAAAAAAAAAAA"
                    + "AAAAAH0AAAAAAFXEAAAAAAAtaGRscgAAAAAAAAAAc291bgAAAAAAAAAAAAAAAFNvdW5kSGFu"
                    + "ZGxlcgAAAAEGbWluZgAAABBzbWhkAAAAAAAAAAAAAAAkZGluZgAAABxkcmVmAAAAAAAAAAEA"
                    + "AAAMdXJsIAAAAAEAAADKc3RibAAAAH5zdHNkAAAAAAAAAAEAAABubXA0YQAAAAAAAAABAAAA"
                    + "AAAAAAAAAQAQAAAAAH0AAAAAAAA2ZXNkcwAAAAADgICAJQABAASAgIAXQBUAAAAAAQ2IAAEN"
                    + "iAWAgIAFEohW5QAGgICAAQIAAAAUYnRydAAAAAAAAQ2IAAENiAAAABBzdHRzAAAAAAAAAAAA"
                    + "AAAQc3RzYwAAAAAAAAAAAAAAFHN0c3oAAAAAAAAAAAAAAAAAAAAQc3RjbwAAAAAAAAAAAAAA"
                    + "KG12ZXgAAAAgdHJleAAAAAAAAAABAAAAAQAAAAAAAAAAAAAAAAAAAD11ZHRhAAAANW1ldGEA"
                    + "AAAAAAAAIWhkbHIAAAAAAAAAAG1kaXJhcHBsAAAAAAAAAAAAAAAACGlsc3QAAABkbW9vZgAA"
                    + "ABBtZmhkAAAAAAAAAAEAAABMdHJhZgAAABx0ZmhkAAIAOAAAAAEAAAQAAAAABAIAAAAAAAAU"
                    + "dGZkdAEAAAAAAAAAAAAAAAAAABR0cnVuAAAAAQAAAAQAAABsAAAAGG1kYXQBGCAHARggBwEY"
                    + "IAcBGCAHAAAAZG1vb2YAAAAQbWZoZAAAAAAAAAACAAAATHRyYWYAAAAcdGZoZAACADgAAAAB"
                    + "AAAEAAAAAAQCAAAAAAAAFHRmZHQBAAAAAAAAAAAAEAAAAAAUdHJ1bgAAAAEAAAAEAAAAbAAA"
                    + "ABhtZGF0ARggBwEYIAcBGCAHARggBw==";
    // Four locally generated black H.264 frames at 64 ms per frame.
    // ffmpeg -f lavfi -i color=black:s=64x64:r=125/8 -frames:v 4 -c:v libx264
    //   -profile:v baseline -preset ultrafast -g 2 -bf 0 -pix_fmt yuv420p -fflags +bitexact
    //   -flags:v +bitexact -bsf:v filter_units=remove_types=6
    //   -movflags +empty_moov+default_base_moof+skip_trailer+frag_keyframe -f mp4 black.mp4
    private static final String BLACK =
            "AAAAHGZ0eXBpc281AAACAGlzbzVpc282bXA0MQAAAsBtb292AAAAbG12aGQAAAAAAAAAAAAA"
                    + "AAAAAAPoAAAAAAABAAABAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAA"
                    + "AAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAAAB53RyYWsAAABcdGtoZAAA"
                    + "AAMAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAA"
                    + "AAEAAAAAAAAAAAAAAAAAAEAAAAAAQAAAAEAAAAAAAYNtZGlhAAAAIG1kaGQAAAAAAAAAAAAA"
                    + "AAAAAD6AAAAAAFXEAAAAAAAtaGRscgAAAAAAAAAAdmlkZQAAAAAAAAAAAAAAAFZpZGVvSGFu"
                    + "ZGxlcgAAAAEubWluZgAAABR2bWhkAAAAAQAAAAAAAAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAA"
                    + "AAABAAAADHVybCAAAAABAAAA7nN0YmwAAACic3RzZAAAAAAAAAABAAAAkmF2YzEAAAAAAAAA"
                    + "AQAAAAAAAAAAAAAAAAAAAAAAQABAAEgAAABIAAAAAAAAAAEMTGF2YyBsaWJ4MjY0AAAAAAAA"
                    + "AAAAAAAAAAAAAAAAAAAY//8AAAAsYXZjQwFCwAr/4QAVZ0LACtoQmwEQAAADAIAAAA+g8SJq"
                    + "AQAEaM4PyAAAABBwYXNwAAAAAQAAAAEAAAAQc3R0cwAAAAAAAAAAAAAAEHN0c2MAAAAAAAAA"
                    + "AAAAABRzdHN6AAAAAAAAAAAAAAAAAAAAEHN0Y28AAAAAAAAAAAAAAChtdmV4AAAAIHRyZXgA"
                    + "AAAAAAAAAQAAAAEAAAAAAAAAAAAAAAAAAAA9dWR0YQAAADVtZXRhAAAAAAAAACFoZGxyAAAA"
                    + "AAAAAABtZGlyYXBwbAAAAAAAAAAAAAAAAAhpbHN0AAAAcG1vb2YAAAAQbWZoZAAAAAAAAAAB"
                    + "AAAAWHRyYWYAAAAcdGZoZAACADgAAAABAAAEAAAAABoBAQAAAAAAFHRmZHQBAAAAAAAAAAAA"
                    + "AAAAAAAgdHJ1bgAAAgUAAAACAAAAeAIAAAAAAAAaAAAACgAAACxtZGF0AAAAFmWIhDomKAAJ"
                    + "AsnJyddddddddddddeAAAAAGQZogEKCMAAAAcG1vb2YAAAAQbWZoZAAAAAAAAAACAAAAWHRy"
                    + "YWYAAAAcdGZoZAACADgAAAABAAAEAAAAABsBAQAAAAAAFHRmZHQBAAAAAAAAAAAACAAAAAAg"
                    + "dHJ1bgAAAgUAAAACAAAAeAIAAAAAAAAbAAAACgAAAC1tZGF0AAAAF2WIggLomKAAKvMnJydd"
                    + "ddddddddddeAAAAABkGaIBCgjA==";

    private static void write(final Buffer output, final int... values) {
        for (final int value : values) {
            output.writeByte(value);
        }
    }

    private static void segment(final Buffer output, final int itag, final int number,
                                final byte[] mp4, final int start, final int length) {
        segment(output, itag, number, mp4, start, length, 128);
    }

    private static void varint(final Buffer output, final int value) {
        int remaining = value;
        while (remaining >= 128) {
            output.writeByte(128 | (remaining & 127));
            remaining >>>= 7;
        }
        output.writeByte(remaining);
    }

    private static void segment(final Buffer output, final int itag, final int number,
                                final byte[] mp4, final int start, final int length,
                                final int segmentMs) {
        final Buffer header = new Buffer();
        write(header, 8, 1, 18, 1, 'v', 24, itag, 32, 7);
        if (number == 0) {
            write(header, 64, 1);
        } else {
            write(header, 72, number, 88);
            varint(header, (number - 1) * segmentMs);
            header.writeByte(96);
            varint(header, segmentMs);
        }
        // Protobuf varint in the media header, UMP prefix integer in the envelope.
        header.writeByte(112);
        varint(header, length);
        write(output, 20, (int) header.size());
        output.write(header.readByteArray());
        final int size = length + 1;
        if (size < 128) {
            write(output, 21, size);
        } else {
            write(output, 21, 128 | (size & 63), size >> 6);
        }
        output.writeByte(1).write(mp4, start, length);
        write(output, 22, 1, 1);
    }

    private static byte[] response(final boolean audio, final boolean init, final int index) {
        final byte[] mp4 = Base64.decode(audio ? SILENCE : BLACK, Base64.DEFAULT);
        final int itag = audio ? 42 : 43;
        final int first = audio ? 692 : 732;
        final int second = audio ? 816 : 888;
        final Buffer output = new Buffer();
        if (init) {
            write(output, 42, 11, 10, 1, 'v', 18, 4, 8, itag, 16, 7, 32, 2);
            segment(output, itag, 0, mp4, 0, first);
        }
        final int start = index == 0 ? first : second;
        final int end = index == 0 ? second : mp4.length;
        segment(output, itag, index + 1, mp4, start, end - start);
        return output.readByteArray();
    }

    private static byte[] requestedMedia(final okhttp3.Request request, final boolean audio)
            throws IOException {
        final Buffer buffer = new Buffer();
        request.body().writeTo(buffer);
        final CodedInputStream input = CodedInputStream.newInstance(buffer.readByteArray());
        if (input.readTag() != 10) {
            throw new IOException("Missing client state");
        }
        final CodedInputStream state = CodedInputStream.newInstance(input.readByteArray());
        if (state.readTag() != 224) {
            throw new IOException("Missing player time");
        }
        final long time = state.readInt64();
        if (time < 0 || time >= 256) {
            throw new IOException("Unexpected fixture position");
        }
        // A cold seek starts at the requested time. On continuation, the first
        // fragment can already be buffered while the player is still at zero.
        final int last = bufferedSegment(input, audio, false);
        if (last == 0) {
            return response(audio, true, time < 128 ? 0 : 1);
        }
        if (last == 1) {
            return response(audio, false, 1);
        }
        throw new IOException("Unexpected buffered fragment");
    }

    private static int formatItag(final byte[] bytes) throws IOException {
        final var format = CodedInputStream.newInstance(bytes);
        if (format.readTag() != 8) {
            throw new IOException("Missing format itag");
        }
        return format.readInt32();
    }

    private static int bufferedSegment(final CodedInputStream input, final boolean audio,
                                       final boolean paired) throws IOException {
        final int requested = audio ? 42 : 43;
        boolean initialized = false;
        boolean sound = false;
        boolean picture = false;
        int last = 0;
        while (!input.isAtEnd()) {
            final int tag = input.readTag();
            if (tag == 18) {
                initialized |= formatItag(input.readByteArray()) == requested;
            } else if (tag == 26) {
                final var range = CodedInputStream.newInstance(input.readByteArray());
                if (range.readTag() != 10) {
                    throw new IOException("Missing range format");
                }
                if (formatItag(range.readByteArray()) == requested) {
                    while (!range.isAtEnd()) {
                        final int field = range.readTag();
                        if (field == 40) {
                            last = range.readInt32();
                            break;
                        }
                        SabrWire.skip(range, field);
                    }
                }
            } else if (tag == 130) {
                sound = formatItag(input.readByteArray()) == 42;
            } else if (tag == 138) {
                picture = formatItag(input.readByteArray()) == 43;
            } else {
                SabrWire.skip(input, tag);
            }
        }
        if (initialized != (last > 0) || (paired && !(sound && picture))) {
            throw new IOException("Inconsistent SABR selection or range");
        }
        return last;
    }

    private static SabrDataSource fixture(final boolean audio, final AtomicInteger calls)
            throws IOException {
        return fixture(audio, calls, 200);
    }

    private static SabrDataSource fixture(final boolean audio, final AtomicInteger calls,
                                          final int expiry) throws IOException {
        final OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            if (calls.incrementAndGet() > 8) {
                throw new IOException("Unexpected fixture request");
            }
            final byte[] media = requestedMedia(chain.request(), audio);
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(media,
                            MediaType.get("application/vnd.yt-ump"))).build();
        }).build();
        final String endpoint = "https://fixture.googlevideo.com/videoplayback?expire=" + expiry;
        return new SabrDataSource(endpoint,
                new SabrTrack("v", audio ? 42 : 43, 7, "", audio, 1, "x"),
                new byte[]{1}, new byte[]{(byte) expiry}, client,
                () -> calls.get() == 0 ? 99000L : 100000L);
    }

    private static final int FRAGMENTS = 32;
    private static final int BATCH_MS = FRAGMENTS * 128;
    private static final int BATCHES = 23; // 94.208 s at normal playback speed.
    private static final int VIDEO_GAP = 15; // 61.440 s buffered.
    private static final int AUDIO_GAP = 17; // 69.632 s buffered.
    private static final int DURATION_MS = BATCHES * BATCH_MS;

    // Repeat the first self-contained fragment with consecutive mfhd sequence
    // numbers and tfdt v1 decode times. The source samples themselves are unchanged.
    private static SabrDataSource continuousTrack(final boolean audio, final int batches,
                                                   final AtomicInteger calls,
                                                   final AtomicLong lastPlayhead,
                                                   final boolean requireAttestation)
            throws IOException {
        final int gap = audio ? AUDIO_GAP : VIDEO_GAP;
        final byte[] mp4 = Base64.decode(audio ? SILENCE : BLACK, Base64.DEFAULT);
        final int itag = audio ? 42 : 43;
        final int first = audio ? 692 : 732;
        final byte[] fragment = Arrays.copyOfRange(mp4, first, audio ? 816 : 888);
        final ByteBuffer boxes = ByteBuffer.wrap(fragment);
        assertEquals(0x6d666864, boxes.getInt(12)); // mfhd
        assertEquals(0x74666474, boxes.getInt(64)); // tfdt
        assertEquals(1, boxes.get(68));

        final OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            final int request = calls.getAndIncrement();
            final int index = request > gap ? request - 1 : request;
            final String expectedHost = audio || index == 0
                    ? "fixture.googlevideo.com" : "video.googlevideo.com";
            final var url = chain.request().url();
            if (index >= batches || !expectedHost.equals(url.host())
                    || !Integer.toString(request).equals(url.queryParameter("rn"))) {
                throw new IOException("Unexpected continuous fixture request");
            }
            final Buffer body = new Buffer();
            chain.request().body().writeTo(body);
            final var input = CodedInputStream.newInstance(body.readByteArray());
            if (input.readTag() != 10) {
                throw new IOException("Missing playback state");
            }
            final var state = CodedInputStream.newInstance(input.readByteArray());
            if (state.readTag() != 224) {
                throw new IOException("Missing playhead");
            }
            final long positionMs = state.readInt64();
            if (state.readTag() != 320 || state.readInt32() != (audio ? 1 : 2)
                    || bufferedSegment(input, audio, true) != index) {
                throw new IOException("Unexpected track mask or buffered segment");
            }
            final long previousMs = lastPlayhead.getAndSet(positionMs);
            // The fixture only resumes once the 15 s target has drawn down to 5 s.
            if (request == gap + 1 && (positionMs < previousMs + 2000
                    || positionMs < gap * BATCH_MS - 5000
                    || positionMs >= gap * BATCH_MS)) {
                throw new IOException("Policy request outside the buffered resume window");
            }

            final Buffer output = new Buffer();
            if (requireAttestation && request == gap + 1) {
                if (audio) {
                    throw new IOException("Unexpected audio POST after video refusal");
                }
                // b60a1: HTTP 200, no video, status 3 with maxRetries=10.
                write(output, 47, 0, 58, 4, 8, 3, 16, 10);
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("required")
                        .body(ResponseBody.create(output.readByteArray(),
                                MediaType.get("application/vnd.yt-ump"))).build();
            }
            if (request == gap) {
                // Both paths start with the same gap. Video receives only the audio itag.
                write(output, 47, 0, 58, 2, 8, 2, 52, 0, 53, 0,
                        35, 13, 8, 152, 117, 16, 152, 117, 24, 224, 212, 3, 58, 1, 56);
                if (!audio) {
                    write(output, 20, 7, 8, 3, 18, 1, 'v', 24, 42,
                            21, 2, 3, 99, 22, 1, 3);
                }
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("policy")
                        .body(ResponseBody.create(output.readByteArray(),
                                MediaType.get("application/vnd.yt-ump"))).build();
            }
            // Long fixtures start pending. Only the success path supplies confirmed media
            // after the gap. Keep the short offline preflight confirmed throughout.
            final int status = batches == BATCHES && request < gap ? 2 : 1;
            write(output, 58, 2, 8, status, 35, 10, 8, 152, 117, 16, 152, 117, 24, 224, 212, 3);
            if (index == 0) {
                if (!audio) {
                    // b49a1 failed when a redirect preceded the format metadata.
                    // Both lengths fit in one byte for this ASCII fixture.
                    final String route = "https://video.googlevideo.com/videoplayback?expire=200";
                    write(output, 43, route.length() + 2, 10, route.length());
                    output.writeUtf8(route);
                }
                write(output, 42, 11, 10, 1, 'v', 18, 4, 8, itag, 16, 7, 32, batches);
                segment(output, itag, 0, mp4, 0, first);
            }
            final Buffer batch = new Buffer();
            for (int i = 0; i < FRAGMENTS; i++) {
                final int number = index * FRAGMENTS + i;
                boxes.putInt(20, number + 1);
                boxes.putLong(72, number * (audio ? 4096L : 2048L));
                batch.write(fragment);
            }
            final byte[] media = batch.readByteArray();
            segment(output, itag, index + 1, media, 0, media.length, BATCH_MS);
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(output.readByteArray(),
                            MediaType.get("application/vnd.yt-ump"))).build();
        }).build();
        return new SabrDataSource("https://fixture.googlevideo.com/videoplayback?expire=200",
                new SabrTrack("v", itag, 7, "", audio, 1, "x"),
                new byte[]{1}, new byte[]{2}, client, () -> 99000L);
    }

    // Two 128 ms silent fragments. Keep the queue tag on the actual ExoPlayer source.
    public static MediaSource offlineAudioSource(final StreamInfoTag tag) throws IOException {
        final var audio = fixture(true, new AtomicInteger());
        audio.attachLog(StreamInfoTag.logOf(tag));
        return SabrMediaSource.create(256, audio, null, null, tag);
    }

    // Give the short offline probe the same observation path as the live probe.
    public static MediaSource offlineProbeSource(final SabrLog log) throws IOException {
        // Keep the entire fixture below the 15 s pacing target. The separate
        // long playback test exercises paced requests across that boundary.
        final int batches = 3;
        final var audio = continuousTrack(true, batches, new AtomicInteger(),
                new AtomicLong(), false);
        final var video = continuousTrack(false, batches, new AtomicInteger(),
                new AtomicLong(), false);
        audio.attachLog(log);
        video.attachLog(log);
        return SabrMediaSource.create(batches * BATCH_MS, audio, video);
    }

    @Test
    public void audioOnlyRefusalComesFromTheAudioLoader() throws Exception {
        audioOnlyProtectionFailure(true);
    }

    @Test
    public void audioOnlyPendingWithoutMediaHasItsOwnErrorMessage() throws Exception {
        audioOnlyProtectionFailure(false);
    }

    private void audioOnlyProtectionFailure(final boolean required) throws Exception {
        final var calls = new AtomicInteger();
        final var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            final int index = calls.getAndIncrement();
            final var out = new Buffer();
            if (index == 0) {
                write(out, 58, 2, 8, 2);
                out.write(requestedMedia(chain.request(), true));
            } else if (index == 1) {
                if (required) {
                    write(out, 47, 0, 58, 4, 8, 3, 16, 10);
                } else {
                    write(out, 58, 2, 8, 2);
                }
            } else {
                throw new IOException("Unexpected audio request after terminal protection");
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(out.readByteArray(),
                            MediaType.get("application/vnd.yt-ump"))).build();
        }).build();
        final var audio = new SabrDataSource(
                "https://fixture.googlevideo.com/videoplayback?expire=200",
                new SabrTrack("v", 42, 7, "", true, 1, "x"), new byte[]{1},
                new byte[]{2}, client, () -> 99000L);
        final var diagnostics = new PoTokenDiagnostics(PoTokenDiagnostics.Origin.FRESH,
                System.nanoTime(), null);
        SabrProofAudit.issued(diagnostics, "Ag==");
        audio.attachProofDiagnostics(diagnostics);
        final var log = new SabrLog(null, true);
        log.configure(SabrBatch.AUDIO_PROBE);
        audio.attachLog(log);
        final var instrumentation = InstrumentationRegistry.getInstrumentation();
        final var reference = new AtomicReference<ExoPlayer>();
        final var failure = new AtomicReference<PlaybackException>();
        final var done = new CountDownLatch(1);
        try {
            instrumentation.runOnMainSync(() -> {
                final var player = new ExoPlayer.Builder(
                        instrumentation.getTargetContext()).build();
                reference.set(player);
                player.addListener(new Player.Listener() {
                    @Override
                    public void onPlayerError(final PlaybackException error) {
                        failure.set(error);
                        done.countDown();
                    }
                });
                player.setMediaSource(SabrMediaSource.create(256, audio, null));
                player.prepare();
                player.play();
            });
            assertTrue("No terminal audio protection response", done.await(20, TimeUnit.SECONDS));
            final var cause = SabrDataSource.ResponseFailure.find(failure.get());
            assertTrue(cause instanceof SabrDataSource.ProtectionFailure protection
                    && protection.isAttestationRequired() == required
                    && protection.isPendingWithoutMedia() != required);
            assertEquals(2, calls.get());
            assertEquals(required ? SabrLog.Protection.REQUIRED : SabrLog.Protection.PENDING,
                    log.protectionReport().audio());
            assertEquals(SabrLog.Protection.UNSEEN, log.protectionReport().video());
            assertTrue(log.summary().contains("lastUmp=" + (required
                    ? "ATTESTATION_REQUIRED" : "PROTECTION_PENDING_NO_COMPLETE_MEDIA")));
            final var context = instrumentation.getTargetContext();
            assertEquals(context.getString(required ? R.string.sabr_attestation_required
                            : R.string.sabr_pending_without_media),
                    ErrorInfo.Companion.getMessage(failure.get(), null, null)
                            .getText(context).toString());
            assertFalse(ErrorInfo.Companion.isRetryable(failure.get()));
            // The interceptor short-circuits the socket. It cannot certify a network write.
            assertTrue(log.summary().contains("proofMatches=2 verifiedWrites=0"));
            log.configure(null);
            assertTrue(log.snapshot().contains("videoCalls=0 lateTargetMs=-1 lateCall=0"));
        } finally {
            if (reference.get() != null) {
                instrumentation.runOnMainSync(() -> reference.get().release());
            }
        }
    }

    @Test
    public void playsBothTracksPastOneMinuteWithoutRebuffering() throws Exception {
        playThroughGap(false);
    }

    @Test
    public void reportsAttestationAtVideoBoundaryWithoutRetryOrFallback() throws Exception {
        playThroughGap(true);
    }

    private void playThroughGap(final boolean required) throws Exception {
        final var audioCalls = new AtomicInteger();
        final var videoCalls = new AtomicInteger();
        final var audioPosition = new AtomicLong();
        final var videoPosition = new AtomicLong();
        final var audio = continuousTrack(true, BATCHES, audioCalls, audioPosition, required);
        final var video = continuousTrack(false, BATCHES, videoCalls, videoPosition, required);
        final var log = new SabrLog(null, false);
        audio.attachLog(log);
        video.attachLog(log);
        final var source = SabrMediaSource.create(DURATION_MS, audio, video);
        final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        final var reference = new AtomicReference<ExoPlayer>();
        final var failure = new AtomicReference<PlaybackException>();
        final var done = new CountDownLatch(1);
        final var endMs = new AtomicLong();
        final var stalls = new AtomicInteger();
        final var selected = new AtomicInteger();
        try {
            instrumentation.runOnMainSync(() -> {
                final var player = new ExoPlayer.Builder(
                        instrumentation.getTargetContext()).build();
                reference.set(player);
                player.addListener(new Player.Listener() {
                    private boolean started;

                    @Override
                    public void onPlayerError(final PlaybackException error) {
                        endMs.set(player.getCurrentPosition());
                        failure.set(error);
                        done.countDown();
                    }

                    @Override
                    public void onPlaybackStateChanged(final int state) {
                        if (state == Player.STATE_READY && !started) {
                            started = true;
                            final Tracks tracks = player.getCurrentTracks();
                            if (tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                                    && tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                                selected.incrementAndGet();
                            }
                        } else if (started && state == Player.STATE_BUFFERING) {
                            stalls.incrementAndGet();
                        } else if (state == Player.STATE_ENDED) {
                            endMs.set(player.getCurrentPosition());
                            done.countDown();
                        }
                    }
                });
                player.setMediaSource(source);
                player.prepare();
                player.play();
            });
            if (!done.await(135, TimeUnit.SECONDS)) {
                final var snapshot = new AtomicReference<String>();
                instrumentation.runOnMainSync(() -> {
                    final var player = reference.get();
                    snapshot.set("state=" + player.getPlaybackState()
                            + " positionMs=" + player.getCurrentPosition()
                            + " bufferedMs=" + player.getBufferedPosition()
                            + " playing=" + player.isPlaying() + " loading=" + player.isLoading());
                });
                fail("Continuous playback timed out " + snapshot.get()
                        + " stalls=" + stalls.get()
                        + " audioCalls=" + audioCalls.get() + " audioMs=" + audioPosition.get()
                        + " videoCalls=" + videoCalls.get() + " videoMs=" + videoPosition.get());
            }
            if (required) {
                assertEquals(1, selected.get());
                assertNotNull("Unexpected natural completion", failure.get());
                final var cause = SabrDataSource.ResponseFailure.find(failure.get());
                assertTrue("Wrong player error", cause instanceof SabrDataSource.ProtectionFailure
                        && ((SabrDataSource.ProtectionFailure) cause).isAttestationRequired());
                final long boundary = VIDEO_GAP * BATCH_MS;
                assertTrue("Unexpected stop at " + endMs.get(),
                        endMs.get() >= boundary - 1000 && endMs.get() <= boundary + 500);
                assertEquals(VIDEO_GAP + 2, videoCalls.get());
                assertEquals(AUDIO_GAP + 1, audioCalls.get());
                final String events = log.snapshot();
                final var evidence = log.protectionReport();
                assertEquals(SabrLog.Protection.REQUIRED, evidence.video());
                assertEquals(SabrLog.Protection.PENDING, evidence.audio());
                assertTrue(evidence.required());
                assertTrue(events.contains("video ATTESTATION_REQUIRED rn=" + (VIDEO_GAP + 1)));
                assertTrue(events.contains("audio POLICY_RESUME_AT_MS "
                        + (AUDIO_GAP * BATCH_MS - 5000)));
                assertTrue(events.contains("audio ATTESTATION_BLOCKED " + (AUDIO_GAP + 1)));
                assertEquals(0, log.fallback());
                return;
            }
            if (failure.get() != null) {
                throw new AssertionError("Continuous playback failed", failure.get());
            }
            assertEquals(1, selected.get());
            assertEquals(0, stalls.get());
            assertTrue("Unexpected end at " + endMs, endMs.get() >= DURATION_MS - 128);
            assertTrue(log.protectionReport().confirmedThrough(90000));
            assertEquals(BATCHES + 1, audioCalls.get());
            assertEquals(BATCHES + 1, videoCalls.get());
            // The final request is due with about 15 s left in the existing buffer.
            for (final long time : new long[]{audioPosition.get(), videoPosition.get()}) {
                assertTrue("Unexpected position at last request " + time,
                        time >= DURATION_MS - BATCH_MS - 15000L && time < DURATION_MS - BATCH_MS);
            }
        } finally {
            if (reference.get() != null) {
                instrumentation.runOnMainSync(() -> reference.get().release());
            }
        }
    }

    @Test
    public void preservesAacSamplesAcrossResponses() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        final SabrDataSource source = fixture(true, calls);
        final SampleQueue queue = SampleQueue.createWithoutDrm(new DefaultAllocator(true, 4096));
        final FragmentedMp4Extractor extractor = new FragmentedMp4Extractor();
        try {
            extractor.init(new ExtractorOutput() {
                @Override
                public TrackOutput track(final int id, final int type) {
                    assertEquals(C.TRACK_TYPE_AUDIO, type);
                    return queue;
                }

                @Override
                public void endTracks() {
                    // Single known audio track.
                }

                @Override
                public void seekMap(final SeekMap seekMap) {
                    // Sequential input only.
                }
            });
            final long size = source.open(new DataSpec.Builder()
                    .setUri(SabrDataSource.TRACK_URI).build());
            final DefaultExtractorInput input = new DefaultExtractorInput(source, 0, size);
            final PositionHolder position = new PositionHolder();
            for (int step = 0; step < 32; step++) {
                final int result = extractor.read(input, position);
                if (result == Extractor.RESULT_END_OF_INPUT) {
                    final Format format = queue.getUpstreamFormat();
                    assertNotNull(format);
                    assertEquals(MimeTypes.AUDIO_AAC, format.sampleMimeType);
                    assertEquals(32000, format.sampleRate);
                    assertEquals(1, format.channelCount);
                    assertEquals(8, queue.getWriteIndex());
                    assertEquals(224000L, queue.getLargestQueuedTimestampUs());
                    assertEquals(2, calls.get());
                    return;
                }
                assertEquals(Extractor.RESULT_CONTINUE, result);
            }
            fail("Missing end of input");
        } finally {
            source.close();
            extractor.release();
            queue.release();
        }
    }

    @Test
    public void playsBothTracksAndSeeksToTheSecondFragment() throws Exception {
        play(false);
    }

    @Test
    public void renewsBothTracksOnceAtTheFragmentBoundary() throws Exception {
        play(true);
    }

    private static void play(final boolean expire) throws Exception {
        final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        final AtomicInteger audioCalls = new AtomicInteger();
        final AtomicInteger videoCalls = new AtomicInteger();
        final AtomicInteger refreshes = new AtomicInteger();
        final int expiry = expire ? 100 : 200;
        final SabrDataSource audio = fixture(true, audioCalls, expiry);
        final SabrDataSource video = fixture(false, videoCalls, expiry);
        final SabrRenewal renewal = new SabrRenewal(new SabrRenewal.Tracks(audio, video), () -> {
            refreshes.incrementAndGet();
            return new SabrRenewal.Tracks(fixture(true, audioCalls), fixture(false, videoCalls));
        });
        final MediaSource source = SabrMediaSource.create(256, audio, video, renewal);
        final AtomicReference<ExoPlayer> reference = new AtomicReference<>();
        final AtomicReference<PlaybackException> failure = new AtomicReference<>();
        final CountDownLatch ended = new CountDownLatch(1);
        final AtomicInteger selected = new AtomicInteger();
        final AtomicInteger seeks = new AtomicInteger();
        try {
            instrumentation.runOnMainSync(() -> {
                final ExoPlayer player = new ExoPlayer.Builder(
                        instrumentation.getTargetContext()).build();
                reference.set(player);
                player.addListener(new Player.Listener() {
                    private boolean started;

                    @Override
                    public void onPlayerError(final PlaybackException error) {
                        failure.set(error);
                        ended.countDown();
                    }

                    @Override
                    public void onPositionDiscontinuity(final Player.PositionInfo oldPosition,
                                                        final Player.PositionInfo newPosition,
                                                        final int reason) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK
                                && newPosition.positionMs == 128) {
                            seeks.incrementAndGet();
                        }
                    }

                    @Override
                    public void onPlaybackStateChanged(final int state) {
                        if (state == Player.STATE_READY && !started) {
                            started = true;
                            final Tracks tracks = player.getCurrentTracks();
                            if (player.isCurrentMediaItemSeekable()
                                    && tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                                    && tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                                selected.incrementAndGet();
                            }
                            player.seekTo(128);
                            player.play();
                        } else if (state == Player.STATE_ENDED) {
                            ended.countDown();
                        }
                    }
                });
                player.setMediaSource(source);
                player.prepare();
            });
            assertTrue("Playback timed out", ended.await(30, TimeUnit.SECONDS));
            if (failure.get() != null) {
                throw new AssertionError("Playback failed", failure.get());
            }
            assertEquals(expire ? 1 : 0, refreshes.get());
            assertEquals(1, selected.get());
            assertEquals(1, seeks.get());
            assertTrue(audioCalls.get() >= 2);
            assertTrue(videoCalls.get() >= 2);
        } finally {
            if (reference.get() != null) {
                instrumentation.runOnMainSync(() -> reference.get().release());
            }
        }
    }
}

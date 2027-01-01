/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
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

import com.google.protobuf.CodedInputStream;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
        final Buffer header = new Buffer();
        write(header, 8, 1, 18, 1, 'v', 24, itag, 32, 7);
        if (number == 0) {
            write(header, 64, 1);
        } else {
            write(header, 72, number, 88);
            if (number == 1) {
                write(header, 0);
            } else {
                write(header, 128, 1);
            }
            write(header, 96, 128, 1);
        }
        // Protobuf varint in the media header, UMP prefix integer in the envelope.
        header.writeByte(112);
        if (length < 128) {
            header.writeByte(length);
        } else {
            write(header, 128 | (length & 127), length >> 7);
        }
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
        if (input.readTag() != 18) {
            return response(audio, true, time < 128 ? 0 : 1);
        }
        input.readByteArray();
        if (input.readTag() != 26) {
            throw new IOException("Missing buffered range");
        }
        final CodedInputStream range = CodedInputStream.newInstance(input.readByteArray());
        while (!range.isAtEnd()) {
            final int tag = range.readTag();
            if (tag == 40 && range.readInt32() == 1) {
                return response(audio, false, 1);
            }
            if (tag == 40 || !range.skipField(tag)) {
                break;
            }
        }
        throw new IOException("Unexpected buffered fragment");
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

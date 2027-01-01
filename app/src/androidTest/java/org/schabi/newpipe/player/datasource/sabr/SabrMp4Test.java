/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.util.Base64;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.extractor.DefaultExtractorInput;
import com.google.android.exoplayer2.extractor.Extractor;
import com.google.android.exoplayer2.extractor.ExtractorOutput;
import com.google.android.exoplayer2.extractor.PositionHolder;
import com.google.android.exoplayer2.extractor.SeekMap;
import com.google.android.exoplayer2.extractor.TrackOutput;
import com.google.android.exoplayer2.extractor.mp4.FragmentedMp4Extractor;
import com.google.android.exoplayer2.source.SampleQueue;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.DefaultAllocator;
import com.google.android.exoplayer2.util.MimeTypes;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicInteger;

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
    private static final int INIT_BYTES = 692;
    private static final int FRAGMENT_BYTES = 124;

    private static void write(final Buffer output, final int... values) {
        for (final int value : values) {
            output.writeByte(value);
        }
    }

    private static byte[] response(final int index) {
        final byte[] mp4 = Base64.decode(SILENCE, Base64.DEFAULT);
        final Buffer output = new Buffer();
        if (index == 0) {
            // Track metadata, then ftyp and moov. The header length is protobuf encoded.
            write(output, 42, 9, 10, 1, 'v', 18, 2, 8, 42, 32, 2);
            write(output, 20, 12, 8, 1, 18, 1, 'v', 24, 42, 64, 1, 112, 180, 5);
            // UMP length includes one header ID byte before the initialization payload.
            write(output, 21, 181, 10, 1);
            output.write(mp4, 0, INIT_BYTES);
            write(output, 22, 1, 1);
        }
        // Each response supplies one moof/mdat pair covering 128 ms.
        write(output, 20, 16 + index, 8, 2, 18, 1, 'v', 24, 42, 72, index + 1, 88);
        if (index == 0) {
            write(output, 0);
        } else {
            write(output, 128, 1);
        }
        write(output, 96, 128, 1, 112, FRAGMENT_BYTES, 21, FRAGMENT_BYTES + 1, 2);
        output.write(mp4, INIT_BYTES + FRAGMENT_BYTES * index, FRAGMENT_BYTES);
        write(output, 22, 1, 2);
        return output.readByteArray();
    }

    @Test
    public void preservesAacSamplesAcrossResponses() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        final OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            final int index = calls.getAndIncrement();
            assertTrue(index < 2);
            assertEquals(Integer.toString(index), chain.request().url().queryParameter("rn"));
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(response(index),
                            MediaType.get("application/vnd.yt-ump"))).build();
        }).build();
        final SabrDataSource source = new SabrDataSource(
                "https://fixture.googlevideo.com/videoplayback",
                new SabrTrack("v", 42, 0, "", true, 1, "x"),
                new byte[]{1}, new byte[]{2}, client);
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
}

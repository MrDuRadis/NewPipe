/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.ENDPOINT;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.Script;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.UMP;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.drain;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.initial;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.join;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.response;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.segment;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.source;
import static org.schabi.newpipe.player.datasource.sabr.SabrTransportFixtures.spec;
import static org.schabi.newpipe.player.datasource.sabr.UmpTrackReaderTest.bytes;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.ResponseBody;

public final class SabrTransportRegressionTest {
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
}

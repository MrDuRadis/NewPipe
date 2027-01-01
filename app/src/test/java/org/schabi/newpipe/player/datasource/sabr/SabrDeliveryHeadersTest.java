/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import org.junit.Test;

import java.util.List;
import java.util.Map;

import okhttp3.Call;
import okhttp3.Request;

public final class SabrDeliveryHeadersTest {
    private static final String WEB = "https://www.youtube.com";
    private static final List<String> ROOT = List.of(WEB);

    @Test
    public void missingAmbiguousAndNonRootValuesNeverReachDelivery() {
        assertEquals(0, SabrDeliveryHeaders.select(Map.of()).size());
        for (final String name : List.of("Origin", "Referer")) {
            final String peer = "Origin".equals(name) ? "Referer" : "Origin";
            assertEquals(0, SabrDeliveryHeaders.select(Map.of(name, ROOT)).size());
            assertEquals(0, SabrDeliveryHeaders.select(Map.of(name, ROOT, peer, ROOT,
                    name.toLowerCase(java.util.Locale.ROOT), ROOT)).size());
            for (final List<String> values : List.of(List.<String>of(), List.of(WEB, WEB),
                    List.of(WEB + "/watch?v=private"), List.of(WEB + ".invalid"),
                    List.of("http://www.youtube.com"), List.of(WEB + "\r\nCookie: secret"))) {
                assertEquals(0, SabrDeliveryHeaders.select(Map.of(name, values, peer, ROOT))
                        .size());
            }
        }
    }

    @Test
    public void selectsOnlyThePairAndLogsPresenceAfterHeadersAreSent() {
        final var headers = SabrDeliveryHeaders.select(Map.of("origin", ROOT, "REFERER", ROOT,
                "User-Agent", List.of("private"), "Cookie", List.of("secret"),
                "Range", List.of("bytes=99-"), "Authorization", List.of("private")));
        assertEquals(2, headers.size());
        assertEquals(WEB, headers.get("Origin"));
        assertEquals(WEB, headers.get("Referer"));
        final var trace = new SabrCallTrace();
        assertFalse(trace.connectionInfo().contains("webDeliveryHeaders=true"));
        final var request = new Request.Builder().url("https://fixture.googlevideo.com/")
                .headers(headers).build();
        trace.requestHeadersEnd(mock(Call.class), request);
        assertTrue(trace.connectionInfo().contains("webDeliveryHeaders=true"));
        assertFalse(trace.failureInfo().contains(WEB));
        assertFalse(trace.failureInfo().contains("fixture"));
    }
}

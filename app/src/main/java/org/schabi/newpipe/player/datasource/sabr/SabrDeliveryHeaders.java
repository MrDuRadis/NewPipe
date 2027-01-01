/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import java.util.List;
import java.util.Map;

import okhttp3.Headers;

/** Restrict WEB media delivery to the two public values in the extractor contract. */
final class SabrDeliveryHeaders {
    private static final String WEB = "https://www.youtube.com";
    private static final Headers EMPTY = new Headers.Builder().build();

    private SabrDeliveryHeaders() {
    }

    static Headers select(final Map<String, List<String>> headers) {
        String origin = null;
        String referer = null;
        for (final var entry : headers.entrySet()) {
            final boolean isOrigin = "Origin".equalsIgnoreCase(entry.getKey());
            if (!isOrigin && !"Referer".equalsIgnoreCase(entry.getKey())) {
                continue;
            }
            final List<String> values = entry.getValue();
            final String value = values != null && values.size() == 1 ? values.get(0) : null;
            if (!WEB.equals(value) || (isOrigin ? origin : referer) != null) {
                return EMPTY;
            }
            if (isOrigin) {
                origin = value;
            } else {
                referer = value;
            }
        }
        if (origin == null || referer == null) {
            return EMPTY;
        }
        return new Headers.Builder().add("Origin", origin).add("Referer", referer).build();
    }
}

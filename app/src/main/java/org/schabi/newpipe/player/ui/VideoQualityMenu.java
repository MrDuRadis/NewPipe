// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.ui;

import android.view.Menu;

import androidx.annotation.Nullable;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.player.mediaitem.MediaItemTag;
import org.schabi.newpipe.player.stream.DeliveryMethod;
import org.schabi.newpipe.player.stream.VideoStream;

/** Render only the selected item's metadata, including when a queue entry was preloaded. */
public final class VideoQualityMenu {
    private VideoQualityMenu() { }

    public static void populate(final Menu menu, final int group,
                                @Nullable final MediaItemTag tag, final boolean webEnabled) {
        menu.clear();
        if (tag == null || tag.getMaybeQuality().isEmpty()) {
            return;
        }
        final var quality = tag.getMaybeQuality().get();
        final VideoStream selected = quality.getSelectedVideoStream();
        if (webEnabled && tag.getServiceId() == ServiceList.YouTube.getServiceId()
                && selected != null && selected.getDeliveryMethod() != DeliveryMethod.SABR) {
            // A source resolved before opt-in has no rejection reason. Do not invent one.
            final int reason = quality.getSabrFallback();
            menu.add(Menu.NONE, Menu.NONE, Menu.NONE,
                    reason == 0 ? R.string.sabr_reopen : reason).setEnabled(false);
        }

        // Item IDs are stream indices, independent of the optional status row.
        final var streams = quality.getSortedVideoStreams();
        for (int i = 0; i < streams.size(); i++) {
            final VideoStream stream = streams.get(i);
            menu.add(group, i, Menu.NONE, label(stream));
        }
    }

    static String label(final VideoStream stream) {
        final String protocol = stream.getDeliveryMethod() == DeliveryMethod.SABR ? "SABR " : "";
        return protocol + MediaFormat.getNameById(stream.getFormatId()) + " "
                + stream.getResolution();
    }
}

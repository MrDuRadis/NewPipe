// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class SabrLogTest {
    @Test
    public void preservesTheFirstFailureWhenTheMiddleIsEvicted() {
        final var log = new SabrLog(null, false);
        log.player(SabrLog.Event.BUFFERING, 0, 2);
        log.player(SabrLog.Event.FIRST_FRAME, 0, 0);
        log.player(SabrLog.Event.PLAYING, 0, 3);
        for (int i = 0; i < 40; i++) {
            log.player(SabrLog.Event.READY, i, 3);
        }
        log.player(SabrLog.Event.BUFFERING, 59900, 2);
        log.player(SabrLog.Event.PLAYER_ERROR, 59914, 2000);
        for (int i = 0; i < 80; i++) {
            log.player(SabrLog.Event.IDLE, i, 1);
        }
        log.player(SabrLog.Event.PLAYER_ERROR, 0, 1000);
        final String report = log.snapshot();
        assertTrue(report.contains("firstPlayerError atMs="));
        assertTrue(report.contains("posMs=59914 code=2000"));
        assertFalse(report.contains("player PLAYER_ERROR posMs=59914"));
        assertTrue(report.contains("bufferingAfterPlaying=1"));
        assertFalse(report.contains("firstPlayingMs=-1"));
        assertFalse(report.contains("firstFrameMs=-1"));
    }

    @Test
    public void separatesRepeatedRequestNumbersAndTracks() {
        final var log = new SabrLog(null, false);
        assertEquals(1, log.request(false, 0, 298, 0, 0, 0, 0, null, null));
        assertEquals(2, log.request(true, 0, 140, 0, 0, 0, 0, null, null));
        assertEquals(3, log.request(false, 0, 298, 55000, 0, 55000, 0, null, null));
        assertTrue(log.snapshot().contains("audio SUMMARY calls=1"));
        assertTrue(log.snapshot().contains("video SUMMARY calls=2"));
        assertTrue(log.snapshot().contains("call=3 aheadMs=0"));
    }

    @Test
    public void distinguishesPlaybackProgressFromSeeksAndUnavailableCounters() {
        final var log = new SabrLog(null, false);
        assertTrue(log.sampleDue());
        log.progress(55029, 4971, true, false, 0.75f, 104, -1);
        assertFalse(log.sampleDue());
        log.seek(55029, 30000);
        assertTrue(log.snapshot().contains("PROGRESS posMs=55029 bufferedMs=4971"
                + " playing=true loading=false speed=0.75 audioOut=104 videoOut=-1"));
        assertTrue(log.snapshot().contains("SEEK fromMs=55029 toMs=30000"));
        SabrLog.reset();
        assertFalse(log.sampleDue());
        assertEquals("", log.snapshot());
    }
}

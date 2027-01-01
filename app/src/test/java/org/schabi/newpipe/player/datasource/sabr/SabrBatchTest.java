// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class SabrBatchTest {
    private static final SabrBatch.Options SLOW =
            new SabrBatch.Options(SabrBatch.Speed.SLOW, true, true, true);
    private static final SabrBatch.Options NORMAL =
            new SabrBatch.Options(SabrBatch.Speed.NORMAL, false, false, false);

    @Before
    @After
    public void resetBatch() {
        SabrLog.reset();
    }

    @Test
    public void optInTracksOnlyActiveItemsAndFreezesTheirOptions() {
        final var first = new SabrLog(null, false);
        SabrLog.activate(first);
        assertEquals("", SabrBatch.export(true));
        SabrBatch.configure(SLOW);
        first.request(false, 0, 298, 60200, 10, 55225, 15000, null, null);
        first.progress(59097, 1085, true, true, 0.75f, 2570, 3550);
        first.progress(60134, 0, false, false, 0.75f, -1, -1);
        first.player(SabrLog.Event.PLAYER_ERROR, 60134, 2000);
        SabrLog.activate(first);
        SabrBatch.configure(NORMAL);
        assertEquals(1, SabrBatch.size());
        final var second = new SabrLog(null, false);
        assertNull(second.plan());
        SabrLog.activate(second);
        first.mark(777);
        final String report = SabrBatch.export(false);
        assertTrue(report.contains("trials=2 evicted=0 detail=false"));
        assertTrue(report.contains("speedPreset=SLOW intervalMs=1000"));
        assertTrue(report.contains("lastPlayingPosMs=59097 audioOut=2570 videoOut=3550"));
        assertTrue(report.contains("requestMs=55225 aheadMs=4975"));
        assertTrue(report.contains("posMs=60134 code=2000"));
        assertTrue(report.contains("speedPreset=NORMAL intervalMs=5000"));
        assertFalse(report.contains("posMs=777"));
        assertFalse(report.contains("video REQUEST"));
        assertTrue(SabrBatch.export(true).contains("video REQUEST 0"));
    }

    @Test
    public void checkpointsAreOptionalOncePerSourceAndNeverAutoResume() {
        final var log = new SabrLog(null, false);
        SabrLog.activate(log);
        SabrBatch.configure(SLOW);
        assertFalse(log.pauseDue(29999));
        assertTrue(log.pauseDue(30500));
        assertFalse(log.pauseDue(30501));
        SabrBatch.configure(NORMAL);
        SabrBatch.configure(SLOW);
        assertFalse(log.pauseDue(30000));
        assertTrue(log.pauseDue(90000));
        assertFalse(log.pauseDue(90001));
        assertEquals(1, SabrBatch.size());
        assertTrue(SabrBatch.export(true).contains("lab PAUSE"));
        assertFalse(SabrBatch.export(true).contains("PLAY_REQUESTED"));
        final var skipped = new SabrLog(null, false);
        SabrLog.activate(skipped);
        assertFalse(skipped.pauseDue(45000));
        assertFalse(skipped.pauseDue(30000));
        final var audio = new SabrLog(null, true);
        SabrLog.activate(audio);
        assertFalse(audio.pauseDue(30000));
        final var direct = new SabrLog(null, false);
        direct.selected(1);
        SabrLog.activate(direct);
        assertFalse(direct.pauseDue(30000));
    }

    @Test
    public void retainsTwentyTrialsAndReportsEveryEviction() {
        SabrBatch.configure(NORMAL);
        for (int i = 0; i < 22; i++) {
            final var item = new SabrLog(null, false);
            SabrLog.activate(item);
            item.mark(10000 + i);
            SabrLog.activate(item);
        }
        SabrLog.activate(null);
        assertEquals(20, SabrBatch.size());
        final String text = SabrBatch.export(true);
        assertTrue(text.contains("evicted=2"));
        assertFalse(text.contains("posMs=10001"));
        assertTrue(text.contains("trial=3 closed"));
        assertTrue(text.contains("trial=22 closed"));
        assertTrue(text.contains("posMs=10021"));
        SabrBatch.clear();
        assertEquals("", SabrBatch.export(false));
        assertEquals(0, SabrBatch.omitted());
        assertNull(SabrBatch.options());
    }

    @Test
    public void extendsOnlyOptedInLogsAndRetainsClosedReportsUntilReset() {
        SabrBatch.configure(SLOW);
        final var log = new SabrLog(null, false);
        SabrLog.activate(log);
        for (int i = 0; i < 210; i++) {
            log.progress(i, 100, true, true, 0.75f, i, i);
        }
        assertTrue(log.snapshot().contains(" dropped=0 "));
        SabrBatch.configure(null);
        assertNull(log.plan());
        final String frozen = SabrBatch.export(true);
        assertTrue(frozen.contains("trial=1 closed"));
        log.mark(9845);
        assertEquals(frozen, SabrBatch.export(true));
        SabrLog.reset();
        assertEquals("", SabrBatch.export(true));
        assertNull(SabrLog.latest());
    }
}

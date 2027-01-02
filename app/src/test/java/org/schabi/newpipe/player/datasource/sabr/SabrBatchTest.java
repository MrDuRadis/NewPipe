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
    public void reattachingReplacesTheOldSnapshotAndPreservesAnonymousKeys() {
        SabrBatch.configure(NORMAL);
        final var first = new SabrLog(null, false, "private-video");
        SabrLog.activate(first);
        first.mark(111);
        SabrLog.activate(null);
        SabrLog.activate(first);
        first.mark(222);
        assertEquals(1, SabrBatch.size());
        final String report = SabrBatch.export(true);
        assertEquals(1, report.split("posMs=111", -1).length - 1);
        assertTrue(report.contains("posMs=222"));
        assertFalse(report.contains("private-video"));
        final String key = report.split(" videoKey=")[1].split(" ")[0];
        assertFalse("unknown".equals(key));
        final var second = new SabrLog(null, false, "private-video");
        SabrLog.activate(second);
        assertEquals(2, SabrBatch.size());
        assertTrue(second.summary().contains("videoKey=" + key + " "));
        assertFalse(second.summary().contains(first.sessionKey));
        final var third = new SabrLog(null, false, "another-video");
        SabrLog.activate(third);
        assertFalse(third.summary().contains("videoKey=" + key + " "));
    }

    @Test
    public void countsUnfinishedPauseAndFreezesItAtFailure() throws InterruptedException {
        SabrBatch.configure(NORMAL);
        final var log = new SabrLog(null, false);
        SabrLog.activate(log);
        log.player(SabrLog.Event.NOT_PLAYING, 30000, 2);
        assertFalse(log.paused());
        log.player(SabrLog.Event.PAUSE_REQUESTED, 30000, 1);
        Thread.sleep(10);
        assertTrue(log.totalPausedMs() > 0);
        assertTrue(log.summary().contains("pauseActive=true"));
        log.player(SabrLog.Event.PLAYER_ERROR, 30000, 2000);
        final long frozen = log.totalPausedMs();
        assertFalse(log.paused());
        assertTrue(log.summary().contains("pauses=1 pausedMs=" + frozen + " pauseActive=false"));
        log.player(SabrLog.Event.PLAY_REQUESTED, 30000, 1);
        assertEquals(frozen, log.totalPausedMs());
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

    private static void activateSelected(final SabrLog log) {
        SabrBatch.selectAudio().bind(log);
        SabrLog.activate(log);
    }

    @Test
    public void unrelatedAudioAndLateResolversCannotConsumeTheSelectedTrial() {
        assertNull(SabrBatch.selectAudio());
        SabrBatch.armAudio(SabrBatch.AudioMode.B_ELAPSED, true);
        final var unselected = new SabrLog(null, true, "same");
        SabrLog.activate(unselected);
        assertNull(unselected.plan());
        assertTrue(SabrBatch.audioArmed());

        final var cancelled = SabrBatch.selectAudio();
        SabrBatch.armAudio(false);
        SabrBatch.armAudio(SabrBatch.AudioMode.B_ELAPSED, true);
        final var replaced = SabrBatch.selectAudio();
        final var latest = SabrBatch.selectAudio();
        final var selected = new SabrLog(null, true, "same");
        latest.bind(selected);
        for (final var old : new SabrBatch.AudioLaunch[]{cancelled, replaced}) {
            final var stale = new SabrLog(null, true, "same");
            old.bind(stale);
            SabrLog.activate(stale);
            assertNull(stale.plan());
            assertTrue(SabrBatch.audioArmed());
            assertEquals(0, SabrBatch.size());
        }

        SabrLog.activate(selected);
        assertEquals(SabrBatch.Speed.HALF, selected.plan().speed);
        assertFalse(SabrBatch.audioArmed());
        assertEquals(1, SabrBatch.size());
        final var subsequent = new SabrLog(null, true, "same");
        latest.bind(subsequent);
        SabrLog.activate(subsequent);
        assertNull(subsequent.plan());
        assertEquals(1, SabrBatch.size());
    }

    @Test
    public void generalPreferencesDoNotInterruptAnActiveAudioTrial() {
        SabrBatch.armAudio(SabrBatch.AudioMode.C_RATE, true);
        final var log = new SabrLog(null, true);
        activateSelected(log);
        log.speed(0.5f, 0);
        SabrBatch.configure(null);
        SabrBatch.configure(NORMAL);
        assertEquals(SabrBatch.Speed.HALF, log.plan().speed);
        assertEquals(new SabrWire.Timing(5000, 0.5f), log.audioTiming(5000));
        assertEquals(1, SabrBatch.size());
        assertTrue(SabrBatch.export(false).contains("trial=1 current"));
        log.player(SabrLog.Event.PLAYING, 0, 3);
        log.player(SabrLog.Event.PLAYER_ERROR, 69800, 2000);
        log.progress(69800, 0, false, false, 1f, -1, -1);
        assertTrue(log.summary().contains("trialSpeed=0.5 measuredSpeed=0.5 speedChangedAtMs=-1"));
        SabrBatch.detach(SabrBatch.CloseReason.PLAYER_RELEASED);
        assertTrue(SabrBatch.export(false).contains("closedBy=PLAYER_RELEASED"));
        final var next = new SabrLog(null, true);
        SabrLog.activate(next);
        assertEquals(NORMAL, next.plan());
        assertFalse(next.isAudioTrial());
        SabrBatch.clear();
        assertNull(next.plan());
        assertEquals(0, SabrBatch.size());
    }

    @Test
    public void audioProbeUsesOneActivatedAudioSourceAndKeepsTheLastReport() {
        SabrBatch.armAudio(true);
        final var picture = new SabrLog(null, false);
        SabrLog.activate(picture);
        assertTrue(SabrBatch.audioArmed());
        assertNull(picture.plan());
        final var sound = new SabrLog(null, true);
        assertEquals(0, SabrBatch.size());
        activateSelected(sound);
        SabrLog.activate(sound);
        assertFalse(SabrBatch.audioArmed());
        assertEquals(SabrBatch.Speed.NORMAL, sound.plan().speed);
        assertFalse(sound.pauseDue(30000));
        assertTrue(sound.pauseDue(90300));
        assertFalse(sound.pauseDue(90301));
        final var other = new SabrLog(null, true);
        SabrLog.activate(other);
        assertNull(other.plan());
        assertNull(sound.plan());
        assertTrue(sound.snapshot().contains("audioProbe targetMs=90000 result=INCOMPLETE"));
        assertFalse(other.snapshot().contains("audioProbe"));
        assertEquals(1, SabrBatch.size());
        assertTrue(SabrBatch.export(false).contains("audioProbe targetMs=90000 result=INCOMPLETE"));
        SabrBatch.armAudio(true);
        SabrBatch.clear();
        assertFalse(SabrBatch.audioArmed());
    }

    @Test
    public void clockTrialIsOptInAndCannotLeakToPairedOrSubsequentPlayback() {
        SabrBatch.armAudio(true, true);
        final var paired = new SabrLog(null, false);
        SabrLog.activate(paired);
        assertFalse(paired.audioClockActive());
        final var current = new SabrLog(null, true);
        assertFalse(current.audioClockActive());
        activateSelected(current);
        assertTrue(current.audioClockActive());
        assertFalse(SabrBatch.audioArmed());
        current.seek(10000, 20000);
        assertFalse(current.audioClockActive());
        final var next = new SabrLog(null, true);
        SabrLog.activate(next);
        assertFalse(next.audioClockActive());
        assertTrue(SabrBatch.export(false).contains("trial=B_ELAPSED"));
        SabrBatch.armAudio(true, true);
        SabrBatch.armAudio(false);
        SabrLog.activate(new SabrLog(null, true));
        assertEquals(1, SabrBatch.size());
    }

    @Test
    public void rateTrialUsesObservedSpeedAndStaysWithOneActivatedAudioSource() {
        SabrBatch.armAudio(SabrBatch.AudioMode.C_RATE, true);
        final var paired = new SabrLog(null, false);
        SabrLog.activate(paired);
        assertEquals(SabrWire.Timing.OMIT, paired.audioTiming(45));
        final var log = new SabrLog(null, true);
        activateSelected(log);
        assertEquals(SabrBatch.Speed.HALF, log.plan().speed);
        assertEquals(new SabrWire.Timing(4000, -1), log.audioTiming(4000));
        log.progress(0, 0, false, true, 0.75f, -1, -1);
        assertEquals(new SabrWire.Timing(5000, 0.75f), log.audioTiming(5000));
        log.speed(0.5f, 0);
        assertEquals(new SabrWire.Timing(6000, 0.5f), log.audioTiming(6000));
        log.seek(10000, 20000);
        assertEquals(SabrWire.Timing.OMIT, log.audioTiming(7000));
        final var next = new SabrLog(null, true);
        SabrLog.activate(next);
        assertNull(next.plan());
        assertEquals(SabrWire.Timing.OMIT, next.audioTiming(8000));
        assertTrue(log.summary().contains("trial=C_RATE trialSpeed=0.5 measuredSpeed=0.5"));
    }

    @Test
    public void halfSpeedInBDoesNotSendRateOrChangeTheBaseline() {
        SabrBatch.armAudio(SabrBatch.AudioMode.B_ELAPSED, true);
        final var timed = new SabrLog(null, true);
        activateSelected(timed);
        assertEquals(SabrBatch.Speed.HALF, timed.plan().speed);
        timed.speed(0.5f, 0);
        assertEquals(new SabrWire.Timing(5000, -1), timed.audioTiming(5000));
        SabrBatch.armAudio(SabrBatch.AudioMode.A_BASELINE, true);
        final var control = new SabrLog(null, true);
        activateSelected(control);
        assertEquals(SabrBatch.Speed.NORMAL, control.plan().speed);
        assertEquals(SabrWire.Timing.OMIT, control.audioTiming(5000));
        assertEquals(SabrWire.Timing.OMIT, timed.audioTiming(6000));
    }

    @Test
    public void audioProbeDoesNotPauseDirectOrDeclareASeekSuccessful() {
        SabrBatch.armAudio(true);
        final var direct = new SabrLog(null, true);
        direct.selected(1);
        activateSelected(direct);
        assertFalse(direct.pauseDue(90000));
        assertTrue(direct.summary().contains("result=DIRECT"));
        final var seek = new SabrLog(null, true);
        SabrBatch.armAudio(true);
        activateSelected(seek);
        seek.seek(0, 90000);
        assertTrue(seek.summary().contains("result=INVALID_START_OR_TRACKS"));
    }

    @Test
    public void b80ResumeBeforePlayingIsInvalidEvenWithNoPlayerSeek() {
        final var log = new SabrLog(null, true);
        SabrBatch.armAudio(SabrBatch.AudioMode.C_RATE, false);
        log.track(true, SabrLog.Event.OPEN, 0, 0);
        log.request(true, 0, 140, 0, 0, 0, 0, null, null);
        activateSelected(log);
        log.progress(69845, 0, false, true, 1, -1, -1);
        assertEquals(SabrWire.Timing.OMIT, log.audioTiming(4864));
        log.request(true, 1, 140, 0, 0, 0, 0, null, null);
        log.track(true, SabrLog.Event.OPEN, 69845, 0);
        for (int i = 0; i < 3; i++) {
            log.request(true, i, 140, 69845, 0, 69845, 0, null, null);
        }
        log.player(SabrLog.Event.PLAYER_ERROR, 69845, 2000);
        SabrLog.activate(null);
        final String report = SabrBatch.export(false);
        assertTrue(report.contains("result=INVALID_RESUME startMs=-1 moved=false"));
        assertTrue(report.contains("audioStart opens=2 firstOpenMs=0 lastOpenMs=69845"));
        assertTrue(report.contains("firstNonzeroOpenMs=69845 firstRequestMs=0 firstPosMs=69845"));
        assertTrue(report.contains("initialCalls=2 continuations=3"));
        assertTrue(report.contains("firstPlayerError"));
        assertFalse(log.pauseDue(90000));
    }

    @Test
    public void detectsReopenAndKeepsRefusalsVisibleOnAnInvalidTrial() {
        final var log = new SabrLog(null, true);
        log.configure(SabrBatch.AUDIO_CLOCK);
        log.track(true, SabrLog.Event.OPEN, 0, 0);
        log.player(SabrLog.Event.PLAYING, 0, 3);
        log.track(true, SabrLog.Event.OPEN, 0, 0);
        assertTrue(log.summary().contains("result=INVALID_REOPEN"));
        assertFalse(log.audioClockActive());
        assertFalse(log.pauseDue(90000));
        final int call = log.request(true, 0, 140, 0, 0, 0, 0, null, null);
        log.protection(true, call, SabrWire.ProtectionStatus.REQUIRED);
        assertTrue(log.summary().contains("result=ATTESTATION_REQUIRED"));
    }

    @Test
    public void comparesOnlyArmedAudioItemsAndNeverExportsTheirOriginalIds() {
        for (final String id : new String[]{"private-a", "private-a", "private-b", null}) {
            SabrBatch.armAudio(true);
            final var log = new SabrLog(null, true, id);
            activateSelected(log);
            assertTrue(log.isAudioTrial());
            log.player(SabrLog.Event.PLAYER_ERROR, 0, 2000);
        }
        final String report = SabrBatch.export(false);
        assertTrue(report.contains("trials=4"));
        assertTrue(report.contains("result=NO_PLAYBACK"));
        assertTrue(report.contains("videoVsPreviousAudio=SAME"));
        assertTrue(report.contains("videoVsPreviousAudio=DIFFERENT"));
        assertTrue(report.contains("videoVsPreviousAudio=UNKNOWN"));
        assertFalse(report.contains("private-"));
        SabrLog.activate(null);
        assertTrue(SabrBatch.export(true).contains("videoVsPreviousAudio=UNKNOWN"));
        final var other = new SabrLog(null, true);
        SabrLog.activate(other);
        assertFalse(other.isAudioTrial());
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

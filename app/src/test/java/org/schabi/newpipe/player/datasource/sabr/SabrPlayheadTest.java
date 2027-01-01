/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.SequenceableLoader;

import org.junit.Test;

public final class SabrPlayheadTest {
    @Test
    public void tracksExoPlayerPositionAcrossPauseSeekAndPreroll() {
        final var position = new SabrPlayhead();
        final var loader = position.createCompositeSequenceableLoader();
        assertEquals(-1, position.getAsLong());
        loader.continueLoading(6123999);
        assertEquals(6123, position.getAsLong());
        loader.reevaluateBuffer(6123999);
        assertEquals(6123, position.getAsLong());
        loader.reevaluateBuffer(1234000);
        assertEquals(1234, position.getAsLong());
        loader.continueLoading(-400);
        assertEquals(-1, position.getAsLong());
    }

    @Test
    public void resumesBothProgressiveTracksEvenWhenOnePreparedFurtherAhead() {
        for (final boolean audioAhead : new boolean[]{true, false}) {
            final var audio = mock(SequenceableLoader.class);
            final var video = mock(SequenceableLoader.class);
            when(audio.getNextLoadPositionUs()).thenReturn(audioAhead ? 128000L : 0L);
            when(video.getNextLoadPositionUs()).thenReturn(audioAhead ? 0L : 128000L);
            when(video.continueLoading(0)).thenReturn(true, false);
            when(audio.continueLoading(0)).thenReturn(true, false);
            final var playhead = new SabrPlayhead();
            final var merged = playhead.createCompositeSequenceableLoader(video, audio);
            assertEquals(0, merged.getNextLoadPositionUs());
            assertTrue(merged.continueLoading(0));
            verify(video).continueLoading(0);
            verify(audio).continueLoading(0);
            assertFalse(merged.continueLoading(0));
            assertEquals(0, playhead.getAsLong());
        }
    }

    @Test
    public void skipsFinishedTracksAndReportsProgressFromTheSecondTrack() {
        final var ended = mock(SequenceableLoader.class);
        final var active = mock(SequenceableLoader.class);
        when(ended.getNextLoadPositionUs()).thenReturn(C.TIME_END_OF_SOURCE);
        when(active.getNextLoadPositionUs()).thenReturn(1200000L);
        when(active.continueLoading(1000000L)).thenReturn(true);
        final var merged = new SabrPlayhead().createCompositeSequenceableLoader(ended, active);
        assertTrue(merged.continueLoading(1000000L));
        verify(ended, times(0)).continueLoading(1000000L);
        verify(active).continueLoading(1000000L);
        when(active.getNextLoadPositionUs()).thenReturn(C.TIME_END_OF_SOURCE);
        assertFalse(merged.continueLoading(1000000L));
        verify(active).continueLoading(1000000L);
    }
}

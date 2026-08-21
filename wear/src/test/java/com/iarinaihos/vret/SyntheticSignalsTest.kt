package com.iarinaihos.vret

import com.iarinaihos.vret.data.sensor.SyntheticSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntheticSignalsTest {

    @Test
    fun `ppg waveform is a plausible sensor signal`() {
        val waveform = SyntheticSignals.ppgWaveform(
            SyntheticSignals.flatRrSeries(meanRrMs = 800, beats = 10)
        )

        assertTrue(waveform.isNotEmpty())
        // Real PPG counts sit on a large positive DC offset rather than oscillating about zero
        assertTrue("PPG should never go negative", waveform.all { it > 0 })
        assertTrue("PPG should actually vary", waveform.distinct().size > 10)
    }

    @Test
    fun `ppg waveform has the expected length for its sampling rate`() {
        val rr = SyntheticSignals.flatRrSeries(meanRrMs = 1_000, beats = 10)
        val waveform = SyntheticSignals.ppgWaveform(rr, samplingHz = 25)

        // 10 beats of exactly 1s at 25 Hz
        assertEquals(250, waveform.size)
    }

    @Test
    fun `generated series are deterministic for a given seed`() {
        assertEquals(
            SyntheticSignals.rrSeries(seed = 7L),
            SyntheticSignals.rrSeries(seed = 7L)
        )
        assertTrue(
            SyntheticSignals.rrSeries(seed = 7L) != SyntheticSignals.rrSeries(seed = 8L)
        )
    }

    @Test
    fun `flat series has no variability at all`() {
        val flat = SyntheticSignals.flatRrSeries(meanRrMs = 800, beats = 20)
        assertEquals(1, flat.distinct().size)
    }
}

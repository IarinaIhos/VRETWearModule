package com.iarinaihos.vret

import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.SyntheticSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The synthetic generator is only useful if the beats it claims to contain are actually
 * recoverable. These tests establish that, which is what lets the phone's R-peak detector be
 * validated against known ground truth in the next phase.
 */
class SyntheticSignalsTest {

    @Test
    fun `ecg waveform has the expected length for its sampling rate`() {
        val rr = SyntheticSignals.flatRrSeries(meanRrMs = 1_000, beats = 10)
        val waveform = SyntheticSignals.ecgWaveform(rr, samplingHz = 500)

        // 10 beats of exactly 1s at 500 Hz.
        assertEquals(5_000, waveform.size)
    }

    @Test
    fun `ecg r peaks land at the requested intervals`() {
        val rrMs = 800
        val beats = 12
        val samplingHz = EcgPacket.ECG_SAMPLING_HZ
        val waveform = SyntheticSignals.ecgWaveform(
            SyntheticSignals.flatRrSeries(meanRrMs = rrMs, beats = beats),
            samplingHz = samplingHz
        )

        val peaks = findPeaks(waveform, threshold = 0.5f)
        assertEquals("Every beat should produce one detectable R peak", beats, peaks.size)

        val recoveredIntervals = peaks.zipWithNext { a, b -> (b - a) * 1000 / samplingHz }
        recoveredIntervals.forEach { interval ->
            assertTrue(
                "Recovered interval $interval should be close to $rrMs",
                abs(interval - rrMs) <= 4
            )
        }
    }

    @Test
    fun `ecg waveform reflects variability in the rr series`() {
        val rr = listOf(700, 900, 700, 900, 700, 900)
        val samplingHz = EcgPacket.ECG_SAMPLING_HZ
        val peaks = findPeaks(
            SyntheticSignals.ecgWaveform(rr, samplingHz = samplingHz),
            threshold = 0.5f
        )

        val recovered = peaks.zipWithNext { a, b -> (b - a) * 1000 / samplingHz }
        // Alternating 700/900 must come back as alternating, not averaged to 800.
        assertTrue(recovered.isNotEmpty())
        recovered.forEachIndexed { index, interval ->
            val expected = rr[index]
            assertTrue(
                "Interval $index was $interval, expected near $expected",
                abs(interval - expected) <= 8
            )
        }
    }

    @Test
    fun `ppg waveform is a plausible sensor signal`() {
        val waveform = SyntheticSignals.ppgWaveform(
            SyntheticSignals.flatRrSeries(meanRrMs = 800, beats = 10)
        )

        assertTrue(waveform.isNotEmpty())
        // Real PPG counts sit on a large positive DC offset rather than oscillating about zero.
        assertTrue("PPG should never go negative", waveform.all { it > 0 })
        assertTrue("PPG should actually vary", waveform.distinct().size > 10)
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

    /** Local maxima above a threshold, with a refractory gap so one beat yields one peak. */
    private fun findPeaks(
        signal: List<Float>,
        threshold: Float,
        refractorySamples: Int = 100
    ): List<Int> {
        val peaks = mutableListOf<Int>()
        for (i in 1 until signal.size - 1) {
            if (signal[i] < threshold) continue
            if (signal[i] < signal[i - 1] || signal[i] < signal[i + 1]) continue
            if (peaks.isNotEmpty() && i - peaks.last() < refractorySamples) {
                if (signal[i] > signal[peaks.last()]) peaks[peaks.lastIndex] = i
                continue
            }
            peaks.add(i)
        }
        return peaks
    }
}

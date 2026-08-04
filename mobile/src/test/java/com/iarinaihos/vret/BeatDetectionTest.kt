package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.PanTompkins
import com.iarinaihos.vret.domain.analysis.PpgBeatDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Each waveform is generated from a known RR series, so these assert the detectors recover the
 * intervals that were put in - not merely that they find "some" peaks.
 */
class BeatDetectionTest {

    // ---------- ECG ----------

    @Test
    fun `r peak detection recovers a regular rhythm`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 20)
        val result = PanTompkins.detect(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)

        assertEquals("Should find one beat per generated beat", 20, result.beatCount)
        result.rrIntervalsMs.forEach {
            assertTrue("Recovered $it, expected about 800", abs(it - 800) <= 10)
        }
    }

    @Test
    fun `r peak detection recovers a varying rhythm`() {
        val rr = listOf(700, 900, 750, 850, 700, 900, 800, 780)
        val result = PanTompkins.detect(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)

        // Alternating intervals must come back distinct, not smoothed toward the mean.
        assertEquals(rr.size, result.beatCount)
        result.rrIntervalsMs.forEachIndexed { index, recovered ->
            val expected = rr[index]
            assertTrue(
                "Interval $index recovered as $recovered, expected about $expected",
                abs(recovered - expected) <= 15
            )
        }
    }

    @Test
    fun `r peak detection survives additive noise`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 20)
        // The adaptive threshold exists for exactly this case.
        val noisy = TestSignals.ecgWaveform(rr, noiseAmplitude = 0.05)
        val result = PanTompkins.detect(noisy, TestSignals.ECG_HZ)

        assertTrue("Expected close to 20 beats, got ${result.beatCount}", result.beatCount >= 18)
        result.rrIntervalsMs.forEach {
            assertTrue("Recovered $it under noise", abs(it - 800) <= 25)
        }
    }

    @Test
    fun `hrv computed from detected beats matches the generated variability`() {
        // Alternating 750/850 gives successive differences of exactly 100 ms, so RMSSD is 100.
        val rr = List(20) { if (it % 2 == 0) 750 else 850 }
        val result = PanTompkins.detect(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)

        val rmssd = HrvMetrics.rmssd(result.rrIntervalsMs)
        assertTrue("RMSSD came out $rmssd, expected about 100", abs(rmssd - 100.0) <= 12.0)
    }

    @Test
    fun `ecg detection rejects input too short to analyse`() {
        assertEquals(0, PanTompkins.detect(listOf(0.1f, 0.2f), TestSignals.ECG_HZ).beatCount)
        assertEquals(0, PanTompkins.detect(emptyList(), TestSignals.ECG_HZ).beatCount)
    }

    @Test
    fun `ecg detection tolerates a flat lead-off segment`() {
        // What a finger lifted off the crown actually looks like.
        val flat = List(TestSignals.ECG_HZ * 5) { 0f }
        assertEquals(0, PanTompkins.detect(flat, TestSignals.ECG_HZ).beatCount)
    }

    // ---------- PPG ----------

    @Test
    fun `ppg detection recovers a regular pulse`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 30)
        val result = PpgBeatDetector.detect(
            green = TestSignals.ppgWaveform(rr),
            samplingHz = TestSignals.PPG_HZ
        )

        assertTrue(result.hasUsableBeats)
        // 25 Hz gives 40 ms resolution, so a beat can only be located to within one sample.
        result.rrIntervalsMs.forEach {
            assertTrue("Recovered $it, expected about 800", abs(it - 800) <= 45)
        }
    }

    @Test
    fun `ppg detection is not fooled by the dicrotic notch`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 30)
        val result = PpgBeatDetector.detect(
            green = TestSignals.ppgWaveform(rr),
            samplingHz = TestSignals.PPG_HZ
        )

        // The old naive detector counted the notch as a beat, roughly doubling the rate.
        val impliedBpm = HrvMetrics.heartRate(result.rrIntervalsMs)
        assertTrue("Implied rate $impliedBpm bpm suggests double counting", impliedBpm in 65..85)
    }

    @Test
    fun `ppg detection removes baseline drift`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 30)
        // Wander far larger than the pulse itself, as produced by wrist movement.
        val drifting = TestSignals.ppgWaveform(rr, driftAmplitude = 200_000)
        val result = PpgBeatDetector.detect(green = drifting, samplingHz = TestSignals.PPG_HZ)

        assertTrue(result.hasUsableBeats)
        val impliedBpm = HrvMetrics.heartRate(result.rrIntervalsMs)
        assertTrue("Drift threw the rate off: $impliedBpm bpm", impliedBpm in 65..85)
    }

    @Test
    fun `ppg samples flagged bad by the sensor are excluded`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 30)
        val green = TestSignals.ppgWaveform(rr)
        // Half the window unusable: below the quality floor, so nothing is derived from it.
        val status = List(green.size) { if (it % 2 == 0) 0 else -1 }

        val result = PpgBeatDetector.detect(green, status, TestSignals.PPG_HZ)

        assertTrue("Should refuse a half-bad window", result.rrIntervalsMs.isEmpty())
        assertEquals(0.5f, result.signalQuality, 0.01f)
    }

    @Test
    fun `ppg reports signal quality from the status flags`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 30)
        val green = TestSignals.ppgWaveform(rr)
        val allGood = List(green.size) { 0 }

        val result = PpgBeatDetector.detect(green, allGood, TestSignals.PPG_HZ)

        assertEquals(1.0f, result.signalQuality, 0.001f)
    }

    @Test
    fun `ppg recovers hrv smaller than the sampling interval`() {
        // Alternating 810/790 ms gives successive differences of exactly 20 ms, so the true
        // RMSSD is 20. At 25 Hz one sample spans 40 ms, so without sub-sample interpolation
        // every difference would quantise to 0 or 40 ms and RMSSD would be badly inflated -
        // which is exactly what was observed on real hardware (166 ms against a true ~20).
        val rr = List(60) { if (it % 2 == 0) 810 else 790 }
        val result = PpgBeatDetector.detect(
            green = TestSignals.ppgWaveform(rr),
            samplingHz = TestSignals.PPG_HZ
        )

        assertTrue(result.hasUsableBeats)
        val rmssd = HrvMetrics.rmssd(result.rrIntervalsMs)
        assertTrue(
            "RMSSD came out $rmssd, expected near 20 - peak interpolation is not working",
            abs(rmssd - 20.0) <= 12.0
        )
    }

    @Test
    fun `ppg does not invent variability in a perfectly regular pulse`() {
        // A metronomic pulse has zero variability. Any RMSSD here is pure timing error, so
        // this bounds how much the detector fabricates.
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 60)
        val result = PpgBeatDetector.detect(
            green = TestSignals.ppgWaveform(rr),
            samplingHz = TestSignals.PPG_HZ
        )

        val rmssd = HrvMetrics.rmssd(result.rrIntervalsMs)
        assertTrue("Fabricated RMSSD of $rmssd from a regular pulse", rmssd <= 12.0)
    }

    @Test
    fun `implausible intervals never reach an hrv calculation`() {
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 20)
        val result = PanTompkins.detect(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)

        // A single 4-second gap would otherwise dominate RMSSD entirely.
        result.rrIntervalsMs.forEach {
            assertTrue("Implausible interval $it leaked through", it in 300..2_000)
        }
    }
}

package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.PpgBeatDetector
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.BiometricSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session-time defences against junk HRV: the baseline-derived refractory that stops the
 * dicrotic notch being counted as a beat, and the reliability flag that now refuses windows
 * failing the same detection-quality gate calibration is built on.
 */
class SessionSignalGateTest {

    // ---- refractoryFromBaseline: half the resting beat period, clamped to [300, 400] ms

    @Test
    fun `refractory is half the baseline beat period`() {
        assertEquals(350, PpgBeatDetector.refractoryFromBaseline(700.0))
    }

    @Test
    fun `slow resting rhythms are clamped at the ceiling`() {
        // 904 ms resting RR (the observed patient) halves to 452, above the 400 ms ceiling
        // that keeps genuine beats detectable up to 150 bpm under exposure.
        assertEquals(PpgBeatDetector.MAX_REFRACTORY_MS, PpgBeatDetector.refractoryFromBaseline(904.0))
        assertEquals(PpgBeatDetector.MAX_REFRACTORY_MS, PpgBeatDetector.refractoryFromBaseline(2_000.0))
    }

    @Test
    fun `fast resting rhythms keep the permissive default`() {
        assertEquals(PpgBeatDetector.REFRACTORY_MS, PpgBeatDetector.refractoryFromBaseline(500.0))
    }

    @Test
    fun `a missing baseline falls back to the default`() {
        assertEquals(PpgBeatDetector.REFRACTORY_MS, PpgBeatDetector.refractoryFromBaseline(0.0))
        assertEquals(PpgBeatDetector.REFRACTORY_MS, PpgBeatDetector.refractoryFromBaseline(-1.0))
    }

    // ---- detection under the baseline-derived refractory

    @Test
    fun `a slow steady rhythm is read at its true rate, not double-counted`() {
        // The synthetic pulse carries a second-harmonic bump mid-cycle — the notch analogue.
        // With the refractory derived from this rhythm's own baseline, every interval must be
        // a whole beat: nothing shorter than the refractory, mean at the true period, and the
        // RMSSD of a metronomic series near zero rather than pinned high by half-beats.
        val trueRr = 900
        val waveform = TestSignals.ppgWaveform(TestSignals.flatRrSeries(trueRr, beats = 40))

        val detection = PpgBeatDetector.detect(
            green = waveform,
            samplingHz = TestSignals.PPG_HZ,
            refractoryMs = PpgBeatDetector.refractoryFromBaseline(trueRr.toDouble())
        )

        assertTrue("expected usable beats", detection.hasUsableBeats)
        val meanRr = HrvMetrics.meanRr(detection.rrIntervalsMs)
        assertTrue("mean RR $meanRr should be within 50 ms of $trueRr", Math.abs(meanRr - trueRr) < 50)
        assertTrue(
            "no interval may be shorter than the refractory",
            detection.rrIntervalsMs.all { it >= PpgBeatDetector.MAX_REFRACTORY_MS }
        )
        val rmssd = HrvMetrics.rmssd(detection.series)
        assertTrue("metronomic series must not read as high HRV (rmssd=$rmssd)", rmssd < 20.0)
    }

    // ---- isReliable now includes the detection-quality gate

    @Test
    fun `a window failing the quality gate is not reliable however clean the sensor claims`() {
        val junk = sample(hrvQuality = 0.4f)
        assertFalse(junk.isReliable)
    }

    @Test
    fun `a window passing the gate keeps the original reliability rules`() {
        assertTrue(sample(hrvQuality = 0.5f).isReliable)
        assertFalse(sample(hrvQuality = 1f, beatCount = 3).isReliable)
        assertFalse(sample(hrvQuality = 1f, signalQuality = 0.5f).isReliable)
    }

    private fun sample(
        hrvQuality: Float,
        beatCount: Int = 30,
        signalQuality: Float = 1f
    ) = BiometricSample(
        timestampMs = 0L,
        hr = 66,
        rmssd = 46.5,
        pnn50 = 26.7,
        sdnn = 56.2,
        meanRr = 904.0,
        anxietyIndex = 0f,
        alertLevel = AlertLevel.NONE,
        signalQuality = signalQuality,
        beatCount = beatCount,
        hrvQuality = hrvQuality
    )
}

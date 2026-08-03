package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.AlertThresholds
import com.iarinaihos.vret.domain.repository.CalibrationRepositoryImpl
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * End-to-end calibration: a raw ECG waveform in, a usable baseline out. This is the path the
 * watch actually drives, so it covers R-peak detection and the HRV maths together.
 */
class CalibrationBaselineTest {

    @Test
    fun `a baseline is derived from a raw ecg recording`() = runTest {
        val repository = CalibrationRepositoryImpl()
        // 30 seconds of resting rhythm alternating 800/810 ms: successive differences are
        // +/-10 ms, so RMSSD should land near 10.
        val rr = List(37) { if (it % 2 == 0) 800 else 810 }
        val waveform = TestSignals.ecgWaveform(rr)

        val stored = repository.computeFromEcg(waveform, TestSignals.ECG_HZ)

        assertTrue("Expected calibration to succeed", stored)
        val profile = repository.calibrationProfile.value
        assertNotNull(profile)
        assertTrue(
            "RMSSD came out ${profile!!.baselineRmssd}, expected about 10",
            abs(profile.baselineRmssd - 10.0) <= 6.0
        )
        assertTrue(
            "Mean RR came out ${profile.baselineMeanRR}, expected about 805",
            abs(profile.baselineMeanRR - 805.0) <= 15.0
        )
        assertTrue(
            "Baseline HR came out ${profile.baselineHr}, expected about 75",
            abs(profile.baselineHr - 75) <= 3
        )
        assertEquals(TestSignals.ECG_HZ, profile.samplingHz)
        assertTrue(repository.hasValidProfile())
    }

    @Test
    fun `the captured waveform and intervals are kept for review`() = runTest {
        val repository = CalibrationRepositoryImpl()
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 37)

        repository.computeFromEcg(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)

        // The therapist reviews these before deciding to start the session.
        assertTrue(repository.calibrationWaveform.value.isNotEmpty())
        assertTrue(repository.calibrationRrIntervals.value.size >= 30)
    }

    @Test
    fun `a recording with too few beats is rejected`() = runTest {
        val repository = CalibrationRepositoryImpl()
        // Only a few seconds of contact - not enough to describe a resting state.
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 5)

        val stored = repository.computeFromEcg(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)

        assertTrue("Should refuse to build a baseline", stored.not())
        assertNull(repository.calibrationProfile.value)
        assertTrue(repository.hasValidProfile().not())
    }

    @Test
    fun `a flat recording produces no baseline`() = runTest {
        val repository = CalibrationRepositoryImpl()
        // What a finger never touching the crown looks like.
        val flat = List(TestSignals.ECG_HZ * 30) { 0f }

        assertTrue(repository.computeFromEcg(flat, TestSignals.ECG_HZ).not())
        assertNull(repository.calibrationProfile.value)
    }

    @Test
    fun `session thresholds follow from the calibrated baseline`() = runTest {
        val repository = CalibrationRepositoryImpl()
        val rr = TestSignals.rrSeries(meanRrMs = 800, beats = 37, variabilityMs = 40)

        repository.computeFromEcg(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)
        val profile = repository.calibrationProfile.value!!
        val thresholds = AlertThresholds.fromBaseline(profile)

        // The whole point of calibrating: thresholds are this patient's numbers, not constants.
        assertEquals(
            profile.baselineRmssd * (1 - AlertThresholds.RMSSD_ELEVATED_DROP),
            thresholds.rmssdElevated,
            0.001
        )
        assertEquals(
            profile.baselineHr * (1 + AlertThresholds.HR_HIGH_RISE),
            thresholds.heartRateHigh,
            0.001
        )
    }

    @Test
    fun `reset clears the baseline between patients`() = runTest {
        val repository = CalibrationRepositoryImpl()
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 37)
        repository.computeFromEcg(TestSignals.ecgWaveform(rr), TestSignals.ECG_HZ)
        assertTrue(repository.hasValidProfile())

        repository.reset()

        assertNull(repository.calibrationProfile.value)
        assertTrue(repository.calibrationWaveform.value.isEmpty())
        assertTrue(repository.calibrationRrIntervals.value.isEmpty())
    }
}

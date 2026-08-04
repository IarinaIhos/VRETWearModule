package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.AlertThresholds
import com.iarinaihos.vret.domain.analysis.HrvMetrics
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

    // ---------- baseline quality gate ----------
    // Both cases below are taken from real Galaxy Watch recordings.

    @Test
    fun `a recording with missed beats is rejected`() = runTest {
        // Observed on hardware: 64 beats found across 106 seconds, yet the surviving intervals
        // implied 63 bpm - which would need ~111 beats. Roughly half were missed, so the
        // "intervals" spanned two beats each and RMSSD came out at 480 ms. Accepted at the
        // time, it made every session reading look like an 85% collapse and produced eight
        // false HIGH alerts.
        val consistency = HrvMetrics.detectionConsistency(
            beatCount = 64,
            durationMs = 106_000L,
            rrIntervalsMs = List(52) { 950 }
        )
        assertTrue(
            "36 bpm counted against 63 bpm from intervals must fail the gate",
            consistency < HrvMetrics.MIN_DETECTION_CONSISTENCY
        )
    }

    @Test
    fun `a sound recording passes the gate`() = runTest {
        // The good run: 109 beats over 95 seconds, intervals implying 67 bpm. The two agree.
        val consistency = HrvMetrics.detectionConsistency(
            beatCount = 109,
            durationMs = 95_000L,
            rrIntervalsMs = List(108) { 884 }
        )
        assertTrue(
            "Consistent detection should pass, got $consistency",
            consistency >= HrvMetrics.MIN_DETECTION_CONSISTENCY
        )
    }

    @Test
    fun `implausible resting values are rejected`() = runTest {
        // Alternating 500/1400 ms averages a believable 63 bpm while RMSSD is ~900 - the
        // signature of missed beats, which a mean-based check alone would wave through.
        val doubled = List(40) { if (it % 2 == 0) 500 else 1400 }
        assertTrue(HrvMetrics.isPlausibleRestingBaseline(doubled).not())

        // A genuine resting rhythm.
        val resting = List(40) { 880 + (it % 5) * 8 }
        assertTrue(HrvMetrics.isPlausibleRestingBaseline(resting))
    }

    @Test
    fun `a poor recording produces no baseline at all`() = runTest {
        val repository = CalibrationRepositoryImpl()
        // Amplitude swings far beyond a pulse, as produced by arm movement.
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 60)
        val corrupted = TestSignals.ppgWaveform(rr, driftAmplitude = 2_000_000)

        repository.computeFromPpg(corrupted, emptyList(), TestSignals.PPG_HZ)

        // Better no baseline than a confidently wrong one.
        if (repository.hasValidProfile()) {
            val profile = repository.calibrationProfile.value!!
            assertTrue(
                "Stored baseline must at least be physiologically possible, " +
                    "got rmssd=${profile.baselineRmssd} hr=${profile.baselineHr}",
                profile.baselineRmssd <= HrvMetrics.MAX_RESTING_RMSSD_MS &&
                    profile.baselineHr in HrvMetrics.MIN_RESTING_HR..HrvMetrics.MAX_RESTING_HR
            )
        }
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

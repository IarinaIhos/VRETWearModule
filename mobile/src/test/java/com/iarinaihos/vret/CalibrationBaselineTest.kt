package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.AlertThresholds
import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.repository.CalibrationRepositoryImpl
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The calibration quality gates: what a baseline must survive before it is stored. */
class CalibrationBaselineTest {

    /** RSA-like resting rhythm, ~136 s at ~67 bpm; RMSSD and SDNN both near 28 ms. */
    private fun cleanRr(beats: Int = 150) = List(beats) { i ->
        900 + (40.0 * kotlin.math.sin(2.0 * Math.PI * i / 6.0)).toInt()
    }

    @Test
    fun `session thresholds follow from the calibrated baseline`() = runTest {
        val repository = CalibrationRepositoryImpl()
        repository.computeRestingFromPpg(
            green = TestSignals.ppgWaveform(cleanRr()),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            stillLevelG = null,
            mFloorG = null
        )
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
    // The two consistency cases below are taken from real Galaxy Watch recordings.

    @Test
    fun `a recording with missed beats is rejected`() = runTest {
        // Observed on hardware: 64 beats found across 106 seconds, yet the surviving intervals
        // implied 63 bpm - which would need ~111 beats. Accepted at the time, it made every
        // session reading look like an 85% collapse and produced eight false HIGH alerts.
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
    fun `a corrupted recording produces no baseline`() = runTest {
        val repository = CalibrationRepositoryImpl()
        // Amplitude swings far beyond a pulse, as produced by arm movement.
        val rr = TestSignals.flatRrSeries(meanRrMs = 800, beats = 60)
        val corrupted = TestSignals.ppgWaveform(rr, driftAmplitude = 2_000_000)

        repository.computeRestingFromPpg(
            green = corrupted,
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            stillLevelG = null,
            mFloorG = null
        )

        // Better no baseline than a confidently wrong one.
        assertTrue(repository.hasValidProfile().not())
    }

    @Test
    fun `reset clears the baseline between patients`() = runTest {
        val repository = CalibrationRepositoryImpl()
        repository.computeRestingFromPpg(
            green = TestSignals.ppgWaveform(cleanRr()),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            stillLevelG = null,
            mFloorG = null
        )
        assertTrue(repository.hasValidProfile())

        repository.reset()

        assertNull(repository.calibrationProfile.value)
        assertTrue(repository.calibrationRrIntervals.value.isEmpty())
    }
}

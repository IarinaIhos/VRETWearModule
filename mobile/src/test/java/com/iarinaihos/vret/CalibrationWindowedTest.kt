package com.iarinaihos.vret

import com.iarinaihos.vret.domain.repository.CalibrationRepositoryImpl
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two-phase, windowed-median calibration. What these pin down:
 *
 *  - the baseline is the median of 30-second windows, so it survives a corrupted stretch of the
 *    capture that would have poisoned a whole-capture figure;
 *  - the moving phase extends the resting one and is judged by its own gate;
 *  - failure in the moving phase never touches the resting baseline.
 */
class CalibrationWindowedTest {

    /*
     * A respiratory-modulated rhythm, not an alternating one. Strict alternation is precisely
     * the notch-corruption fingerprint (RMSSD ≈ 2 × SDNN) and the ratio filter rejects it —
     * correctly. A sinusoid over a six-beat breathing cycle gives RMSSD ≈ SDNN, which is what
     * genuine resting variability looks like.
     */

    /** ~136 s at ~67 bpm with RSA-like variability; RMSSD and SDNN both near 28 ms. */
    private fun cleanRr(beats: Int = 150) = List(beats) { i ->
        900 + (40.0 * kotlin.math.sin(2.0 * Math.PI * i / 6.0)).toInt()
    }

    /** A calm walking rhythm: ~130 bpm with gentler modulation. */
    private fun walkingRr(beats: Int = 260) = List(beats) { i ->
        460 + (15.0 * kotlin.math.sin(2.0 * Math.PI * i / 6.0)).toInt()
    }

    @Test
    fun `a resting baseline is built from windowed medians`() = runTest {
        val repository = CalibrationRepositoryImpl()

        val ok = repository.computeRestingFromPpg(
            green = TestSignals.ppgWaveform(cleanRr()),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            stillLevelG = 0.006,
            mFloorG = 0.012
        )

        assertTrue("Expected the windowed resting baseline to succeed", ok)
        val profile = repository.calibrationProfile.value
        assertNotNull(profile)
        assertTrue(
            "Median RMSSD came out ${profile!!.baselineRmssd}, expected near 20",
            profile.baselineRmssd in 5.0..60.0
        )
        assertTrue(
            "Median HR came out ${profile.baselineHr}, expected near 67",
            profile.baselineHr in 60..75
        )

        val motion = repository.motionCalibration.value
        assertNotNull("Phase A must record the motion figures it was given", motion)
        assertEquals(0.012, motion!!.mFloorG, 1e-9)
        assertEquals(0.006, motion.stillLevelG, 1e-9)
        assertFalse(motion.hasMovingBaseline)
    }

    @Test
    fun `motion figures are omitted when the accelerometer supplied nothing`() = runTest {
        val repository = CalibrationRepositoryImpl()

        repository.computeRestingFromPpg(
            green = TestSignals.ppgWaveform(cleanRr()),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            stillLevelG = null,
            mFloorG = null
        )

        assertNotNull(repository.calibrationProfile.value)
        // Absent motion data must not masquerade as a measured floor of zero.
        assertNull(repository.motionCalibration.value)
    }

    @Test
    fun `the median shrugs off a corrupted stretch of the capture`() = runTest {
        val repository = CalibrationRepositoryImpl()
        // A missed-beats block in the middle of an otherwise clean capture - the exact shape of
        // recording that produced RMSSD baselines of 69 and 147 from the same person.
        val corrupted = cleanRr(70) +
            List(30) { if (it % 2 == 0) 500 else 1400 } +
            cleanRr(70)

        val ok = repository.computeRestingFromPpg(
            green = TestSignals.ppgWaveform(corrupted),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            stillLevelG = 0.006,
            mFloorG = 0.012
        )

        assertTrue(ok)
        val profile = repository.calibrationProfile.value!!
        assertTrue(
            "The corrupted block must not reach the median; rmssd=${profile.baselineRmssd}",
            profile.baselineRmssd < 60.0
        )
    }

    @Test
    fun `a moving capture without a resting baseline is refused`() = runTest {
        val repository = CalibrationRepositoryImpl()

        val ok = repository.computeMovingFromPpg(
            green = TestSignals.ppgWaveform(walkingRr()),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            movingLevelG = 0.25
        )

        assertFalse("A moving baseline has nothing to extend", ok)
        assertNull(repository.motionCalibration.value)
    }

    @Test
    fun `the moving gate accepts a walking heart rate the resting gate would refuse`() = runTest {
        val repository = CalibrationRepositoryImpl()
        assertTrue(
            repository.computeRestingFromPpg(
                TestSignals.ppgWaveform(cleanRr()), emptyList(), TestSignals.PPG_HZ, 0.006, 0.012
            )
        )

        // ~130 bpm: over the resting cap of 120, comfortably inside the moving cap of 150.
        val ok = repository.computeMovingFromPpg(
            green = TestSignals.ppgWaveform(walkingRr()),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            movingLevelG = 0.25
        )

        assertTrue("A calm walking heart rate must pass the moving gate", ok)
        val motion = repository.motionCalibration.value
        assertNotNull(motion)
        assertTrue(motion!!.hasMovingBaseline)
        assertEquals(0.25, motion.movingLevelG!!, 1e-9)
        assertTrue(
            "Moving HR should read near 130, got ${motion.movingProfile!!.baselineHr}",
            motion.movingProfile!!.baselineHr in 120..140
        )
        // Phase A figures survive alongside.
        assertEquals(0.012, motion.mFloorG, 1e-9)
        assertNotNull("The artefact figure is defined once both phases exist", motion.artefactPercent)
    }

    @Test
    fun `a failed moving capture leaves the resting baseline untouched`() = runTest {
        val repository = CalibrationRepositoryImpl()
        assertTrue(
            repository.computeRestingFromPpg(
                TestSignals.ppgWaveform(cleanRr()), emptyList(), TestSignals.PPG_HZ, 0.006, 0.012
            )
        )
        val before = repository.calibrationProfile.value

        // Far too short to yield any usable windows.
        val ok = repository.computeMovingFromPpg(
            green = TestSignals.ppgWaveform(walkingRr(beats = 20)),
            greenStatus = emptyList(),
            samplingHz = TestSignals.PPG_HZ,
            movingLevelG = 0.25
        )

        assertFalse(ok)
        assertEquals(before, repository.calibrationProfile.value)
        assertFalse(repository.motionCalibration.value!!.hasMovingBaseline)
    }
}

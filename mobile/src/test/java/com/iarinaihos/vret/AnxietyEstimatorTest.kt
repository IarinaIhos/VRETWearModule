package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.AlertThresholds
import com.iarinaihos.vret.domain.analysis.AnxietyEstimator
import com.iarinaihos.vret.domain.analysis.MotionConfidence
import com.iarinaihos.vret.domain.analysis.MotionConfig
import com.iarinaihos.vret.domain.analysis.MotionScore
import com.iarinaihos.vret.domain.analysis.MotionWeights
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.MotionCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests that make weighting-to-zero a safe replacement for discarding.
 *
 * The claim being checked is exact, not approximate: a window whose HRV weight is zero must
 * contribute *nothing*, so a corrupt RMSSD and a sane one must produce byte-identical estimates.
 * If a zero-weight window merely had small influence, an inflated RMSSD would still bend the
 * anxiety curve — which is the whole failure this scheme exists to prevent, only harder to see.
 *
 * Every equality here is asserted with a delta of 0.0 deliberately.
 */
class AnxietyEstimatorTest {

    private val profile = CalibrationProfile(
        baselineRmssd = 50.0,
        baselineMeanRR = 1_000.0,
        baselinePnn50 = 30.0,
        baselineSdnn = 60.0,
        baselineHr = 60,
        beatCount = 60,
        samplingHz = 25,
        timestampMs = 0L
    )

    private val trusted = MotionWeights(hr = 1.0, hrv = 1.0)
    private val hrvWeightedOut =
        MotionWeights(hr = 0.9, hrv = 0.0, hrvFromMotion = 0.0, hrvFromQuality = 0.0)
    private val nothingTrusted =
        MotionWeights(hr = 0.0, hrv = 0.0, hrvFromMotion = 0.0, hrvFromQuality = 0.0)

    @Test
    fun `a zero hrv weight multiplies the hrv term out entirely`() {
        val sane = AnxietyEstimator(profile)
        val garbage = AnxietyEstimator(profile)

        // Same heart rate, wildly different RMSSD - one plausible, one the inflated nonsense a
        // failed detector produces.
        val fromSane = sane.update(rmssd = 45.0, hr = 70, weights = hrvWeightedOut)
        val fromGarbage = garbage.update(rmssd = 9_999.0, hr = 70, weights = hrvWeightedOut)

        assertEquals(fromSane.smoothed, fromGarbage.smoothed, 0.0)
        assertEquals(fromSane.raw, fromGarbage.raw, 0.0)
    }

    @Test
    fun `garbage at zero weight never reaches the smoothed estimate across many windows`() {
        val clean = AnxietyEstimator(profile)
        val corrupt = AnxietyEstimator(profile)

        // Identical trusted history, so both start from the same smoothed value.
        repeat(3) {
            clean.update(rmssd = 40.0, hr = 65, weights = trusted)
            corrupt.update(rmssd = 40.0, hr = 65, weights = trusted)
        }
        assertEquals(clean.current, corrupt.current, 0.0)
        assertTrue("the shared history must be non-trivial", clean.current > 0.0)

        // Then a stretch where HRV is weighted out and the detector is producing nonsense.
        repeat(5) {
            clean.update(rmssd = 45.0, hr = 72, weights = hrvWeightedOut)
            corrupt.update(rmssd = 20_000.0, hr = 72, weights = hrvWeightedOut)
        }

        assertEquals(clean.current, corrupt.current, 0.0)
    }

    @Test
    fun `a zero hrv weight does not drag the estimate toward zero`() {
        val estimator = AnxietyEstimator(profile)

        // Establish a raised estimate from a trusted window: RMSSD well below baseline and a
        // heart rate well above it.
        estimator.update(rmssd = 20.0, hr = 90, weights = trusted)
        val raised = estimator.current
        assertTrue("the estimate must be meaningfully above zero to test this", raised > 0.2)

        // Now a window where HRV is worthless. The HR term still says the patient is aroused,
        // so the estimate must stay up rather than collapse toward an implied zero.
        val result = estimator.update(rmssd = 0.0, hr = 90, weights = hrvWeightedOut)

        assertTrue("a weighted-out HRV term must not pull the estimate down", result.smoothed > 0.2)
    }

    @Test
    fun `no usable evidence holds the previous estimate exactly`() {
        val estimator = AnxietyEstimator(profile)

        estimator.update(rmssd = 20.0, hr = 90, weights = trusted)
        val held = estimator.current
        assertTrue(held > 0.0)

        val result = estimator.update(rmssd = 9_999.0, hr = 200, weights = nothingTrusted)

        assertEquals("the estimate is held, not recomputed", held, result.smoothed, 0.0)
        assertEquals(held, estimator.current, 0.0)
        assertEquals("confidence reports that nothing was measured", 0.0, result.confidence, 0.0)
    }

    @Test
    fun `corrupt interval timing is multiplied out end to end`() {
        // The whole chain, not just the estimator: a still wrist with perfect consistency but
        // the notch-alternation fingerprint must produce w_hrv = 0 from MotionConfidence, and
        // that zero must then keep the inflated RMSSD out of the estimate entirely.
        val config = MotionConfig()
        val still = MotionScore(
            motionLevel = 0.011,
            peakLevel = 0.02,
            activeFraction = 0.04,
            sampleCount = 750,
            spanMs = 30_000
        )
        val corruptWeights = MotionConfidence.weightsFor(
            score = still,
            consistency = 1.000,
            rmssd = 500.0,
            sdnn = 60.0,
            config = config
        )
        assertEquals("the ratio term must zero it", 0.0, corruptWeights.hrv, 0.0)

        val clean = AnxietyEstimator(profile)
        val corrupt = AnxietyEstimator(profile)
        repeat(3) {
            clean.update(rmssd = 40.0, hr = 65, weights = trusted)
            corrupt.update(rmssd = 40.0, hr = 65, weights = trusted)
        }
        val before = corrupt.current
        assertTrue(before > 0.0)

        repeat(4) {
            clean.update(rmssd = 40.0, hr = 65, weights = corruptWeights)
            corrupt.update(rmssd = 500.0, hr = 65, weights = corruptWeights)
        }

        assertEquals(clean.current, corrupt.current, 0.0)
    }

    @Test
    fun `baselines follow the patient between the still and moving anchors`() {
        // Walking calmly, this patient's RMSSD sits at 30 and HR at 84 - measured, not assumed.
        val movingProfile = profile.copy(baselineRmssd = 30.0, baselineHr = 84)
        val cal = MotionCalibration(
            mFloorG = 0.01,
            stillLevelG = 0.01,
            movingLevelG = 0.25,
            movingProfile = movingProfile,
            artefactPercent = -40.0
        )

        // The same physiological reading: RMSSD 30, HR 84 - i.e. exactly the calm-walking state.
        val still = AnxietyEstimator(profile, MotionConfig(), cal)
            .update(rmssd = 30.0, hr = 84, weights = trusted, motionLevel = 0.01)
        val walking = AnxietyEstimator(profile, MotionConfig(), cal)
            .update(rmssd = 30.0, hr = 84, weights = trusted, motionLevel = 0.25)

        // Judged against the seated baseline it reads as arousal; judged against the
        // activity-matched one it reads as the calm it actually is. This is the orthostatic
        // false positive, closed.
        assertTrue("at rest these numbers are genuinely elevated", still.raw > 0.3)
        assertEquals("walking calmly, the same numbers are baseline", 0.0, walking.raw, 1e-6)
    }

    @Test
    fun `without a moving baseline the seated one applies everywhere`() {
        val calWithoutB = MotionCalibration(mFloorG = 0.01, stillLevelG = 0.01)
        val estimator = AnxietyEstimator(profile, MotionConfig(), calWithoutB)

        val atRest = estimator.update(rmssd = 30.0, hr = 84, weights = trusted, motionLevel = 0.01)
        estimator.reset()
        val moving = estimator.update(rmssd = 30.0, hr = 84, weights = trusted, motionLevel = 0.25)

        // No Phase B means no activity matching - identical judgement at any motion level,
        // which is exactly the pre-Phase-5 behaviour.
        assertEquals(atRest.raw, moving.raw, 0.0)
    }

    @Test
    fun `a trusted window does move the estimate`() {
        // Guards the tests above from passing because the estimator is inert.
        val estimator = AnxietyEstimator(profile)
        estimator.update(rmssd = 50.0, hr = 60, weights = trusted)
        val calm = estimator.current

        estimator.update(rmssd = 10.0, hr = 95, weights = trusted)

        assertNotEquals(calm, estimator.current)
        assertTrue(estimator.current > calm)
    }

    @Test
    fun `an indifferent heart rate does not halve a genuine vagal response`() {
        // The 2026-09-02 seated-stressor shape: RMSSD falls hard, HR does not move. Under the
        // old equal average this fused to drop/2 and sat under every anchor; the priors keep a
        // pure-HRV response at 70% of its own magnitude, above the ELEVATED anchor.
        val estimator = AnxietyEstimator(profile)

        // 40% drop at exactly baseline heart rate.
        val result = estimator.update(rmssd = 30.0, hr = 60, weights = trusted)

        assertEquals(0.7 * 0.4, result.raw, 1e-6)
        assertTrue(
            "a sustained response of this size must be able to alert",
            result.raw >= AlertThresholds.ANXIETY_ELEVATED
        )
    }

    @Test
    fun `the first window seeds the estimate rather than climbing from zero`() {
        val estimator = AnxietyEstimator(profile)

        // Both terms agree that the patient is aroused, so the fused value is unambiguous:
        //   RMSSD 20 against a baseline of 50  -> a 0.6 drop
        //   HR 78 against a baseline of 60     -> a 30% rise, the HIGH anchor, so 0.40
        //   fused under the 0.7/0.3 priors     -> 0.3 * 0.40 + 0.7 * 0.60 = 0.54
        val result = estimator.update(rmssd = 20.0, hr = 78, weights = trusted)

        // Tolerance rather than exactness here: `HrvMetrics.anxietyIndex` returns a Float, so
        // the HRV term arrives via single precision and 0.6 reads as 0.60000002. That is fine
        // for a value bounded in 0..1, but it rules out an exact comparison against a decimal
        // literal - unlike the zero-weight tests above, where both sides travel the same path
        // and exactness is the point.
        assertEquals(0.54, result.raw, 1e-6)
        // Seeded, not smoothed from zero. Climbing from zero would give alpha * raw = 0.165,
        // and a patient already aroused when the session opens would read as calm for the first
        // half minute.
        assertEquals(result.raw, result.smoothed, 0.0)
    }
}

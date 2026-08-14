package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.MotionConfidence
import com.iarinaihos.vret.domain.analysis.MotionConfig
import com.iarinaihos.vret.domain.analysis.MotionScore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The weighting scheme replaces a discard path, so what has to be proved is that a corrupt
 * window really can reach a weight of exactly zero — not merely a small one. A floor of 1e-9
 * would leave garbage RMSSD contributing garbage, just quietly.
 */
class MotionConfidenceTest {

    private val config = MotionConfig()

    private fun motion(level: Double) = MotionScore(
        motionLevel = level,
        peakLevel = level,
        activeFraction = 1.0,
        sampleCount = 750,
        spanMs = 30_000
    )

    @Test
    fun `motion weight is exactly zero at and above the high threshold`() {
        assertEquals(
            0.0,
            MotionConfidence.weightFor(config.motionHighHrv, config.motionLowHrv, config.motionHighHrv),
            0.0
        )
        assertEquals(
            0.0,
            MotionConfidence.weightFor(10.0, config.motionLowHrv, config.motionHighHrv),
            0.0
        )
    }

    @Test
    fun `motion weight is exactly one at and below the low threshold`() {
        assertEquals(
            1.0,
            MotionConfidence.weightFor(config.motionLowHrv, config.motionLowHrv, config.motionHighHrv),
            0.0
        )
        assertEquals(
            1.0,
            MotionConfidence.weightFor(0.0, config.motionLowHrv, config.motionHighHrv),
            0.0
        )
    }

    /** A healthy resting shape: SDNN above RMSSD, so the ratio term is fully trusting. */
    private val cleanRmssd = 40.0
    private val cleanSdnn = 50.0

    private fun weights(
        motionLevel: Double = 0.0,
        consistency: Double = 1.0,
        rmssd: Double = cleanRmssd,
        sdnn: Double = cleanSdnn
    ) = MotionConfidence.weightsFor(motion(motionLevel), consistency, rmssd, sdnn, config)

    @Test
    fun `consistency weight is one when counted and interval rates agree`() {
        assertEquals(1.0, MotionConfidence.consistencyWeight(1.0, config), 0.0)
    }

    @Test
    fun `consistency weight is symmetric about perfect agreement`() {
        // Both directions mean trouble: too many peaks for the surviving intervals, or too few.
        val above = MotionConfidence.consistencyWeight(1.20, config)
        val below = MotionConfidence.consistencyWeight(0.80, config)
        assertEquals(above, below, 1e-12)
        assertTrue("a 0.20 deviation should be partly trusted, not discarded", above in 0.1..0.9)
    }

    @Test
    fun `consistency weight is exactly zero once agreement collapses`() {
        val zero = config.qualityDeviationZero
        assertEquals(0.0, MotionConfidence.consistencyWeight(1.0 + zero, config), 0.0)
        assertEquals(0.0, MotionConfidence.consistencyWeight(1.0 - zero, config), 0.0)
        assertEquals(0.0, MotionConfidence.consistencyWeight(3.0, config), 0.0)
    }

    @Test
    fun `nothing recovered weighs exactly zero`() {
        // detectionConsistency returns 0.0 when there are no intervals or no duration.
        assertEquals(0.0, MotionConfidence.consistencyWeight(0.0, config), 0.0)
    }

    // ---------- interval timing, the notch fingerprint ----------

    @Test
    fun `a healthy resting shape is fully trusted by the ratio term`() {
        // SDNN at or above RMSSD is what a genuine resting rhythm looks like.
        assertEquals(1.0, MotionConfidence.ratioWeight(40.0, 50.0, config), 0.0)
        assertEquals(1.0, MotionConfidence.ratioWeight(50.0, 50.0, config), 0.0)
    }

    @Test
    fun `an alternating series is exactly zero-weighted`() {
        // Alternating between two interval lengths gives RMSSD of about twice SDNN - the
        // signature of the detector taking the systolic peak on one beat and the notch on the
        // next. This is the corruption consistency cannot see.
        assertEquals(0.0, MotionConfidence.ratioWeight(100.0, 50.0, config), 0.0)
    }

    @Test
    fun `the ratio term ramps rather than cliff-edging`() {
        // Midway through the band should be partly trusted, so a genuinely high-vagal-tone
        // window near the low end is not discarded outright.
        val midRatio = (config.ratioLow + config.ratioHigh) / 2
        val w = MotionConfidence.ratioWeight(midRatio * 50.0, 50.0, config)
        assertTrue("expected a partial weight, got $w", w > 0.2 && w < 0.8)
    }

    @Test
    fun `the ratio term is skipped when there is almost no variability to divide by`() {
        // Below the SDNN floor the ratio is a division by noise; the other terms govern.
        val tiny = config.sdnnMinForRatio / 2
        assertEquals(1.0, MotionConfidence.ratioWeight(tiny * 10, tiny, config), 0.0)
    }

    @Test
    fun `corrupt interval timing zeroes the hrv weight at a still wrist with perfect consistency`() {
        // The measured failure: motion 0.01 g, consistency 1.00, RMSSD 500 at a resting SDNN.
        val w = weights(motionLevel = 0.011, consistency = 1.000, rmssd = 500.0, sdnn = 60.0)

        assertEquals("motion alone would have trusted it", 1.0, w.hrvFromMotion, 0.0)
        assertEquals("so would consistency", 1.0, w.hrvFromConsistency, 0.0)
        assertEquals(0.0, w.hrvFromRatio, 0.0)
        assertEquals("the product must be exactly zero", 0.0, w.hrv, 0.0)
    }

    // ---------- the combined weights ----------

    @Test
    fun `detection failure zeroes the hrv weight even with a perfectly still wrist`() {
        val w = weights(motionLevel = 0.0, consistency = 2.0)

        assertEquals(1.0, w.hrvFromMotion, 0.0)
        assertEquals(0.0, w.hrvFromQuality, 0.0)
        assertEquals(0.0, w.hrv, 0.0)
    }

    @Test
    fun `heavy motion zeroes the hrv weight even with perfect detection`() {
        val w = weights(motionLevel = 1.0, consistency = 1.0)

        assertEquals(1.0, w.hrvFromQuality, 0.0)
        assertEquals(0.0, w.hrv, 0.0)
    }

    @Test
    fun `a clean still window is fully trusted on every term`() {
        val w = weights()

        assertEquals(1.0, w.hrvFromMotion, 0.0)
        assertEquals(1.0, w.hrvFromConsistency, 0.0)
        assertEquals(1.0, w.hrvFromRatio, 0.0)
        assertEquals(1.0, w.hrv, 0.0)
        assertEquals(1.0, w.hr, 0.0)
    }

    @Test
    fun `the hr weight is untouched by either detection term`() {
        val good = weights(consistency = 1.0)
        val badConsistency = weights(consistency = 5.0)
        val badTiming = weights(rmssd = 500.0, sdnn = 60.0)

        assertEquals(good.hr, badConsistency.hr, 0.0)
        assertEquals(good.hr, badTiming.hr, 0.0)
        assertEquals(1.0, badTiming.hr, 0.0)
    }

    @Test
    fun `unknown motion still applies detection quality`() {
        // No accelerometer is not a reason to trust beats that disagree with themselves.
        val w = MotionConfidence.weightsFor(
            score = null,
            consistency = 2.0,
            rmssd = cleanRmssd,
            sdnn = cleanSdnn,
            config = config
        )

        assertEquals(1.0, w.hrvFromMotion, 0.0)
        assertEquals(0.0, w.hrv, 0.0)
        assertEquals("HR is unaffected by either term here", 1.0, w.hr, 0.0)
    }
}

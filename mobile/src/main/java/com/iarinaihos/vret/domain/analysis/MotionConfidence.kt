package com.iarinaihos.vret.domain.analysis

import kotlin.math.abs

/**
 * How far a window's numbers can be trusted, given how much the wrist was moving.
 *
 * The point of the whole scheme: a moving window is *down-weighted*, never discarded. Discarding
 * leaves the therapist with a blank chart at exactly the moment the patient is most active, and
 * a gap is indistinguishable from a calm patient. A weight keeps every window contributing
 * something proportionate to what it is worth.
 *
 * Two tiers, because the two families of metric fail at different rates. Recovering an average
 * *rate* survives a few corrupted beats; recovering beat-to-beat *timing* does not. So HR stays
 * trusted through movement that has already made RMSSD meaningless, and the estimator leans on
 * HR automatically as motion rises — no branch decides that, the weights do.
 */
data class MotionWeights(
    val hr: Double,
    /** Already the product of the motion and detection-quality terms. */
    val hrv: Double,
    /** The motion term alone, kept for logging and for placing thresholds. */
    val hrvFromMotion: Double = hrv,
    /** Consistency and interval-timing multiplied together. */
    val hrvFromQuality: Double = 1.0,
    /** Counted-versus-interval agreement alone. */
    val hrvFromConsistency: Double = 1.0,
    /** Interval-timing plausibility alone, from the RMSSD/SDNN ratio. */
    val hrvFromRatio: Double = 1.0
) {
    /** What the UI reports: the best evidence available for this window. */
    val confidence: Double get() = maxOf(hr, hrv)

    companion object {
        /**
         * What to use when motion is unknown — an unsupported accelerometer, a dropped channel,
         * or a window the motion buffer no longer covers.
         *
         * Full trust, deliberately. Unknown motion must reproduce the behaviour this system had
         * before motion existed, rather than silently suppressing every reading on a watch that
         * cannot report movement. The cost of being wrong here is the status quo; the cost of
         * defaulting to zero is a console that shows nothing and explains nothing.
         */
        val TRUSTED = MotionWeights(hr = 1.0, hrv = 1.0)
    }
}

/*
 * Why there is no discard path, and no motion ceiling.
 *
 * At high motion — or when detection fails for reasons motion does not predict, such as the
 * dicrotic notch being counted as a beat — the detector can still return intervals, and the
 * RMSSD computed from them is not merely noisy but inflated garbage. The obvious response is a
 * ceiling: above some motion level, throw the window away.
 *
 * This scheme neutralises the same windows without one. Two properties do it:
 *
 *   1. the motion weight reaches a true zero at MOTION_HIGH_HRV, not a small floor, and
 *   2. a detection-quality factor multiplies in, so the weight answers "were beats actually
 *      recovered?" rather than only "how much motion was predicted?"
 *
 * A zero weight times a garbage value contributes zero. That is arithmetically what discarding
 * achieves, with none of what discarding costs: no second code path to keep in agreement with
 * this one, no threshold at which behaviour changes discontinuously, and no window that vanishes
 * from the record. Every window is still computed, still charted, still stored — it simply
 * carries the influence it has earned.
 *
 * Detection quality is itself two factors, because one measure could not see both failures.
 *
 * Consistency compares the counted beat rate against the rate the surviving intervals imply. It
 * catches detection that has partly collapsed — the plausibility filter culls intervals and the
 * two rates diverge. It is blind to the corruption that actually dominates real recordings here:
 * the detector alternating between the systolic peak and the dicrotic notch. That preserves both
 * the beat count and the mean interval, so consistency sits at 1.00 while beat-to-beat timing is
 * destroyed. Measured on this hardware it produced RMSSD of 300-550 ms at a still wrist, on a
 * patient whose true resting baseline is 69-147 ms, with consistency reading 1.00 throughout.
 *
 * The direction of that error is the dangerous one. `anxietyIndex` is a *drop* from baseline
 * clamped at zero, so an inflated RMSSD reads as maximum calm — a corrupt window does not raise
 * a false alarm, it masks a real one.
 *
 * The RMSSD/SDNN ratio is a near-specific fingerprint of it. A genuine resting rhythm has SDNN
 * at or above RMSSD; a series alternating between two lengths gives RMSSD of about twice SDNN.
 * So the two factors together cover both failures, and neither is a discard.
 */
object MotionConfidence {

    /**
     * Linear ramp between the fully-trusted and fully-untrusted motion levels.
     *
     * ```
     * w = clamp((high − level) / (high − low), 0, 1)
     * ```
     *
     * Linear on purpose to start with. A smootherstep or sigmoid would avoid the slope
     * discontinuities at the two corners, but it also makes the relationship between a measured
     * motion level and the weight it produces harder to reason about while the thresholds
     * themselves are still being established. Swap it once the bands are settled.
     */
    fun weightFor(motionLevel: Double, low: Double, high: Double): Double {
        if (high <= low) return if (motionLevel <= low) 1.0 else 0.0
        return ((high - motionLevel) / (high - low)).coerceIn(0.0, 1.0)
    }

    /**
     * How far the detection can be believed, from the agreement between the counted beat rate
     * and the rate the surviving intervals imply.
     *
     * Two-sided, because the ratio errs in both directions and neither is benign. Above 1.0 the
     * detector found more peaks than the surviving intervals account for — the plausibility
     * filter culled intervals, so what remains spans more than one beat each and RMSSD is
     * inflated. Below 1.0 the intervals imply a faster rhythm than the peaks support. Only
     * agreement near 1.0 says the two views of the same window describe the same heart.
     *
     * A ratio of exactly 0 means there was nothing to compare — no intervals, or no duration —
     * which is the strongest possible statement that nothing was recovered, so it weighs zero.
     */
    fun consistencyWeight(consistency: Double, config: MotionConfig): Double {
        if (consistency <= 0.0) return 0.0
        val deviation = abs(consistency - 1.0)
        val full = config.qualityDeviationFull
        val zero = config.qualityDeviationZero
        if (zero <= full) return if (deviation <= full) 1.0 else 0.0
        return ((zero - deviation) / (zero - full)).coerceIn(0.0, 1.0)
    }

    /**
     * Whether the beat-to-beat timing is plausible, from RMSSD against SDNN.
     *
     * A ramp rather than a threshold. A bare `RMSSD > SDNN × 1.2 → reject` is a cliff, and it
     * would punish a genuinely high-vagal-tone window sitting just the wrong side of it — those
     * are the windows where HRV is most informative, not least.
     *
     * Skipped entirely below [MotionConfig.sdnnMinForRatio]. With almost no total variability
     * the ratio is a division by noise, and a window that is merely very regular would be
     * discredited for it. The other terms still govern there.
     */
    fun ratioWeight(rmssd: Double, sdnn: Double, config: MotionConfig): Double {
        if (sdnn < config.sdnnMinForRatio) return 1.0
        val ratio = rmssd / sdnn
        val low = config.ratioLow
        val high = config.ratioHigh
        if (high <= low) return if (ratio <= low) 1.0 else 0.0
        return ((high - ratio) / (high - low)).coerceIn(0.0, 1.0)
    }

    /** Both detection factors, multiplied. Either reaching zero zeroes the product. */
    fun qualityWeight(
        consistency: Double,
        rmssd: Double,
        sdnn: Double,
        config: MotionConfig
    ): Double = consistencyWeight(consistency, config) * ratioWeight(rmssd, sdnn, config)

    /**
     * Both weights for one window, or [MotionWeights.TRUSTED] when motion is unknown.
     *
     * Null scores are not zero-weight scores. "The accelerometer said nothing" and "the wrist
     * was thrashing" are opposite situations, and collapsing them would make a hardware gap look
     * like violent movement. Detection quality still applies in that case: it is measured from
     * the beats themselves and needs no accelerometer.
     *
     * `hr` is untouched by detection quality. Recovering an average rate survives the conditions
     * that destroy beat-to-beat timing, which is the same asymmetry the two motion tiers encode.
     */
    fun weightsFor(
        score: MotionScore?,
        consistency: Double,
        rmssd: Double,
        sdnn: Double,
        config: MotionConfig
    ): MotionWeights {
        val consistencyTerm = consistencyWeight(consistency, config)
        val ratioTerm = ratioWeight(rmssd, sdnn, config)
        val quality = consistencyTerm * ratioTerm
        val motionHrv = if (score == null) {
            1.0
        } else {
            weightFor(score.motionLevel, config.motionLowHrv, config.motionHighHrv)
        }
        val hr = if (score == null) {
            1.0
        } else {
            weightFor(score.motionLevel, config.motionLowHr, config.motionHighHr)
        }

        return MotionWeights(
            hr = hr,
            hrv = motionHrv * quality,
            hrvFromMotion = motionHrv,
            hrvFromQuality = quality,
            hrvFromConsistency = consistencyTerm,
            hrvFromRatio = ratioTerm
        )
    }
}

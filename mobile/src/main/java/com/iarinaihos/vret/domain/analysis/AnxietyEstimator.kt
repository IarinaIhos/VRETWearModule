package com.iarinaihos.vret.domain.analysis

import com.iarinaihos.vret.domain.model.CalibrationProfile

/**
 * One window's arousal estimate, and how much it should be believed.
 */
data class AnxietyEstimate(
    /** This window alone, before smoothing. */
    val raw: Double,
    /** What the therapist sees: confidence-weighted exponential average. */
    val smoothed: Double,
    /** max(w_hr, w_hrv) — the best evidence this window offered. */
    val confidence: Double,
    /** HR-derived arousal, on the same scale as [anxietyFromHrv]. */
    val fromHr: Double,
    /** RMSSD-derived arousal — the existing anxiety index. */
    val fromHrv: Double,
    val weights: MotionWeights
)

/**
 * Fuses the HR and HRV views of arousal, weighted by how much the wrist was moving, and smooths
 * the result over time.
 *
 * Stateful: it carries the smoothed estimate between windows, which is what lets a
 * low-confidence window hold the previous value rather than blank it. Rebuilt per session, like
 * [AlertEvaluator], because both are tied to one patient's baseline.
 *
 * **HRV is weighted, never corrected.** No motion-derived quantity is subtracted from RMSSD,
 * pNN50 or SDNN anywhere in this file. Once movement has corrupted beat timing, the information
 * needed to reconstruct it is gone; a correction would be inventing a number and presenting it
 * with the same authority as a measured one. Down-weighting says "this window is worth less",
 * which is true and defensible. Subtracting would say "this window is worth this other value",
 * which is neither.
 */
class AnxietyEstimator(
    private val profile: CalibrationProfile,
    private val config: MotionConfig = MotionConfig()
) {

    private var smoothed: Double? = null

    fun reset() {
        smoothed = null
    }

    /** The current held estimate, for callers that need it without a new window. */
    val current: Double get() = smoothed ?: 0.0

    fun update(
        rmssd: Double,
        hr: Int,
        weights: MotionWeights
    ): AnxietyEstimate {
        val fromHrv = HrvMetrics.anxietyIndex(rmssd, profile.baselineRmssd).toDouble()
        val fromHr = anxietyFromHr(hr, profile.baselineHr)

        val total = weights.hr + weights.hrv
        val previous = smoothed

        /*
         * Both weights at zero is not "no arousal" — it is "no usable evidence".
         *
         * The fused expression would divide by epsilon and yield zero, which reads on screen as
         * a calm patient at the exact moment the system knows least about them. Holding the
         * previous estimate is the honest response, and the confidence figure is what tells the
         * therapist the value is being held rather than measured.
         */
        if (total < MIN_TOTAL_WEIGHT) {
            val held = previous ?: 0.0
            return AnxietyEstimate(
                raw = held,
                smoothed = held,
                confidence = weights.confidence,
                fromHr = fromHr,
                fromHrv = fromHrv,
                weights = weights
            )
        }

        val raw = (weights.hr * fromHr + weights.hrv * fromHrv) / total

        /*
         * Seeded with the first raw value rather than with zero.
         *
         * An EMA started at zero climbs towards the truth over several windows, so a patient who
         * is already aroused when the session begins would be shown as calm for the first half
         * minute — the opposite of useful. There is nothing to average on the first window, so
         * it is taken as it stands.
         */
        val next = previous?.let { it + weights.confidence * config.smoothingAlpha * (raw - it) }
            ?: raw

        smoothed = next
        return AnxietyEstimate(
            raw = raw,
            smoothed = next,
            confidence = weights.confidence,
            fromHr = fromHr,
            fromHrv = fromHrv,
            weights = weights
        )
    }

    /**
     * Heart-rate arousal, mapped onto the same scale the anxiety index already uses.
     *
     * Piecewise linear through the points the alert thresholds already define: a rise that would
     * be called ELEVATED reads the same here as an RMSSD drop that would be called ELEVATED, and
     * likewise for HIGH. Without that anchoring the two terms would be arbitrary relative to
     * each other, and the fused value would shift whenever the weights moved — the estimate
     * would appear to change because the patient's wrist moved rather than because anything
     * physiological did.
     */
    private fun anxietyFromHr(hr: Int, baselineHr: Int): Double {
        if (baselineHr <= 0 || hr <= 0) return 0.0
        val rise = hr.toDouble() / baselineHr - 1.0
        if (rise <= 0.0) return 0.0

        return when {
            rise <= AlertThresholds.HR_ELEVATED_RISE ->
                rise / AlertThresholds.HR_ELEVATED_RISE * AlertThresholds.ANXIETY_ELEVATED

            rise <= AlertThresholds.HR_HIGH_RISE -> {
                val span = AlertThresholds.HR_HIGH_RISE - AlertThresholds.HR_ELEVATED_RISE
                val into = (rise - AlertThresholds.HR_ELEVATED_RISE) / span
                AlertThresholds.ANXIETY_ELEVATED +
                    into * (AlertThresholds.ANXIETY_HIGH - AlertThresholds.ANXIETY_ELEVATED)
            }

            else -> {
                // Beyond HIGH the same slope continues, so an extreme rise keeps registering as
                // worse rather than flattening the moment it passes the threshold.
                val span = AlertThresholds.HR_HIGH_RISE - AlertThresholds.HR_ELEVATED_RISE
                val slope =
                    (AlertThresholds.ANXIETY_HIGH - AlertThresholds.ANXIETY_ELEVATED) / span
                (AlertThresholds.ANXIETY_HIGH +
                    (rise - AlertThresholds.HR_HIGH_RISE) * slope).coerceAtMost(1.0)
            }
        }
    }

    private companion object {
        /** Below this the fused expression is numerically meaningless, not merely uncertain. */
        const val MIN_TOTAL_WEIGHT = 1e-3
    }
}

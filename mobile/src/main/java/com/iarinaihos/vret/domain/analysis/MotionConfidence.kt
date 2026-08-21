package com.iarinaihos.vret.domain.analysis

import kotlin.math.abs

/** Per-window trust weights for the two metric families*/
data class MotionWeights(
    val hr: Double,
    /** Product of the motion and detection-quality terms*/
    val hrv: Double,
    /** The motion term alone, kept for logging*/
    val hrvFromMotion: Double = hrv,
    /** Consistency and interval-timing terms multiplied*/
    val hrvFromQuality: Double = 1.0,
    /** Counted-versus-interval agreement alone*/
    val hrvFromConsistency: Double = 1.0,
    /** Interval-timing plausibility alone, from the RMSSD/SDNN ratio*/
    val hrvFromRatio: Double = 1.0
) {
    /** Reported to the UI: the best evidence available for this window*/
    val confidence: Double get() = maxOf(hr, hrv)

    companion object {
        /** Used when motion is unknown; full trust*/
        val TRUSTED = MotionWeights(hr = 1.0, hrv = 1.0)
    }
}

object MotionConfidence {

    /** Linear ramp between the fully-trusted and fully-untrusted motion levels:
     * w = clamp((high - level) / (high - low), 0, 1)*/
    fun weightFor(motionLevel: Double, low: Double, high: Double): Double {
        if (high <= low) return if (motionLevel <= low) 1.0 else 0.0
        return ((high - motionLevel) / (high - low)).coerceIn(0.0, 1.0)
    }

    /** Weight from the deviation of the consistency ratio from 1.0, ramped between
     * qualityDeviationFull and qualityDeviationZero; a ratio of 0 weighs zero*/
    fun consistencyWeight(consistency: Double, config: MotionConfig): Double {
        if (consistency <= 0.0) return 0.0
        val deviation = abs(consistency - 1.0)
        val full = config.qualityDeviationFull
        val zero = config.qualityDeviationZero
        if (zero <= full) return if (deviation <= full) 1.0 else 0.0
        return ((zero - deviation) / (zero - full)).coerceIn(0.0, 1.0)
    }

    /** Weight from the RMSSD/SDNN ratio, ramped between ratioLow and ratioHigh; skipped
     * (returns 1) below sdnnMinForRatio*/
    fun ratioWeight(rmssd: Double, sdnn: Double, config: MotionConfig): Double {
        if (sdnn < config.sdnnMinForRatio) return 1.0
        val ratio = rmssd / sdnn
        val low = config.ratioLow
        val high = config.ratioHigh
        if (high <= low) return if (ratio <= low) 1.0 else 0.0
        return ((high - ratio) / (high - low)).coerceIn(0.0, 1.0)
    }

    /** Both detection factors, multiplied*/
    fun qualityWeight(
        consistency: Double,
        rmssd: Double,
        sdnn: Double,
        config: MotionConfig
    ): Double = consistencyWeight(consistency, config) * ratioWeight(rmssd, sdnn, config)

    /** Both weights for one window; a null motion score means unknown motion and gives full
     * motion trust, with detection quality still applied. hr is not affected by detection
     * quality*/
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

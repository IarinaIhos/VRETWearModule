package com.iarinaihos.vret.domain.analysis

import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.CalibrationProfile

/**
 * Session thresholds, all expressed as proportional offsets from this patient's own ECG
 * baseline. Nothing here is an absolute physiological constant - that is the entire point.
 */
data class AlertThresholds(
    val rmssdElevated: Double,
    val rmssdHigh: Double,
    val heartRateElevated: Double,
    val heartRateHigh: Double,
    val pnn50Elevated: Double,
    val pnn50High: Double,
    val anxietyElevated: Double,
    val anxietyHigh: Double
) {

    fun elevatedFor(metric: AlertMetric): Double = when (metric) {
        AlertMetric.RMSSD -> rmssdElevated
        AlertMetric.HEART_RATE -> heartRateElevated
        AlertMetric.PNN50 -> pnn50Elevated
        AlertMetric.ANXIETY_INDEX -> anxietyElevated
    }

    fun highFor(metric: AlertMetric): Double = when (metric) {
        AlertMetric.RMSSD -> rmssdHigh
        AlertMetric.HEART_RATE -> heartRateHigh
        AlertMetric.PNN50 -> pnn50High
        AlertMetric.ANXIETY_INDEX -> anxietyHigh
    }

    /** Classifies a reading, respecting whether a rise or a fall is the concerning direction. */
    fun classify(metric: AlertMetric, value: Double): AlertLevel {
        val elevated = elevatedFor(metric)
        val high = highFor(metric)
        return if (metric.higherIsWorse) {
            when {
                value >= high -> AlertLevel.HIGH
                value >= elevated -> AlertLevel.ELEVATED
                else -> AlertLevel.NONE
            }
        } else {
            when {
                value <= high -> AlertLevel.HIGH
                value <= elevated -> AlertLevel.ELEVATED
                else -> AlertLevel.NONE
            }
        }
    }

    fun baselineFor(metric: AlertMetric, profile: CalibrationProfile): Double = when (metric) {
        AlertMetric.RMSSD -> profile.baselineRmssd
        AlertMetric.HEART_RATE -> profile.baselineHr.toDouble()
        AlertMetric.PNN50 -> profile.baselinePnn50
        // The anxiety index is already defined as a drop from baseline, so its own baseline is zero.
        AlertMetric.ANXIETY_INDEX -> 0.0
    }

    companion object {
        /** RMSSD falling 30% below rest is the first sign of sympathetic activation. */
        const val RMSSD_ELEVATED_DROP = 0.30
        const val RMSSD_HIGH_DROP = 0.50

        /** Heart rate rising above rest, proportionally rather than by a fixed bpm count. */
        const val HR_ELEVATED_RISE = 0.15
        const val HR_HIGH_RISE = 0.30

        const val PNN50_ELEVATED_DROP = 0.40
        const val PNN50_HIGH_DROP = 0.60

        /** The anxiety index is itself a fractional drop from baseline, so these are absolute. */
        const val ANXIETY_ELEVATED = 0.30
        const val ANXIETY_HIGH = 0.50

        fun fromBaseline(profile: CalibrationProfile): AlertThresholds = AlertThresholds(
            rmssdElevated = profile.baselineRmssd * (1 - RMSSD_ELEVATED_DROP),
            rmssdHigh = profile.baselineRmssd * (1 - RMSSD_HIGH_DROP),
            heartRateElevated = profile.baselineHr * (1 + HR_ELEVATED_RISE),
            heartRateHigh = profile.baselineHr * (1 + HR_HIGH_RISE),
            pnn50Elevated = profile.baselinePnn50 * (1 - PNN50_ELEVATED_DROP),
            pnn50High = profile.baselinePnn50 * (1 - PNN50_HIGH_DROP),
            anxietyElevated = ANXIETY_ELEVATED,
            anxietyHigh = ANXIETY_HIGH
        )
    }
}

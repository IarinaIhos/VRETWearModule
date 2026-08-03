package com.iarinaihos.vret.domain.analysis

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Time-domain HRV measures over a series of RR (inter-beat) intervals in milliseconds.
 *
 * Extracted from the repositories so the maths can be tested against hand-computed values -
 * it was previously duplicated as private helpers in two places.
 */
object HrvMetrics {

    /** Average inter-beat interval. */
    fun meanRr(rrIntervalsMs: List<Int>): Double =
        if (rrIntervalsMs.isEmpty()) 0.0 else rrIntervalsMs.average()

    /**
     * Root mean square of successive differences. The primary short-term HRV measure and the
     * one the anxiety index is built on, because it drops sharply under acute stress.
     */
    fun rmssd(rrIntervalsMs: List<Int>): Double {
        val diffs = successiveDiffs(rrIntervalsMs)
        if (diffs.isEmpty()) return 0.0
        return sqrt(diffs.map { it.pow(2) }.average())
    }

    /** Percentage of successive differences greater than 50 ms. */
    fun pnn50(rrIntervalsMs: List<Int>): Double {
        val diffs = successiveDiffs(rrIntervalsMs)
        if (diffs.isEmpty()) return 0.0
        return diffs.count { abs(it) > 50.0 }.toDouble() / diffs.size * 100.0
    }

    /** Standard deviation of the intervals themselves. */
    fun sdnn(rrIntervalsMs: List<Int>): Double {
        if (rrIntervalsMs.isEmpty()) return 0.0
        val mean = rrIntervalsMs.average()
        return sqrt(rrIntervalsMs.map { (it - mean).pow(2) }.average())
    }

    /** Heart rate in beats per minute implied by the mean interval. */
    fun heartRate(rrIntervalsMs: List<Int>): Int {
        val mean = meanRr(rrIntervalsMs)
        if (mean <= 0.0) return 0
        return (60_000.0 / mean).toInt()
    }

    /**
     * Fractional drop in RMSSD relative to this patient's own calibrated baseline, clamped to
     * 0..1. Relative rather than absolute because resting RMSSD varies enormously between
     * people - a fixed threshold would be meaningless across patients.
     */
    fun anxietyIndex(currentRmssd: Double, baselineRmssd: Double): Float {
        if (baselineRmssd <= 0.0) return 0f
        val drop = (baselineRmssd - currentRmssd) / baselineRmssd
        return drop.toFloat().coerceIn(0f, 1f)
    }

    private fun successiveDiffs(rrIntervalsMs: List<Int>): List<Double> =
        if (rrIntervalsMs.size < 2) {
            emptyList()
        } else {
            rrIntervalsMs.zipWithNext { a, b -> (b - a).toDouble() }
        }
}

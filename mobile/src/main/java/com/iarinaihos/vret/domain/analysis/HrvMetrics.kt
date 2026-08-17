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

    /*
     * Gap-aware forms, for a series the artefact filter has punched holes in.
     *
     * They take differences only between intervals that were adjacent in the recording *and*
     * both survived. A difference measured across a removed beat describes the removal, not the
     * rhythm — and since RMSSD squares its differences, letting one through would reinstate the
     * artefact the filter was applied to remove.
     */

    fun rmssd(series: RrSeries): Double {
        val diffs = successiveDiffsWithinSegments(series)
        if (diffs.isEmpty()) return 0.0
        return sqrt(diffs.map { it.pow(2) }.average())
    }

    fun pnn50(series: RrSeries): Double {
        val diffs = successiveDiffsWithinSegments(series)
        if (diffs.isEmpty()) return 0.0
        return diffs.count { abs(it) > 50.0 }.toDouble() / diffs.size * 100.0
    }

    private fun successiveDiffsWithinSegments(series: RrSeries): List<Double> =
        series.segments.flatMap { segment ->
            if (segment.size < 2) {
                emptyList()
            } else {
                segment.zipWithNext { a, b -> (b - a).toDouble() }
            }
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

    /**
     * Whether a set of intervals can plausibly describe a person at rest.
     *
     * Guards against the failure that matters most: if the detector misses beats, the
     * "intervals" it reports span two real beats, and RMSSD explodes. That produces a baseline
     * which makes every later reading look like a collapse - a permanent false alarm. A
     * resting RMSSD above [MAX_RESTING_RMSSD_MS] is not physiology, it is missed beats.
     */
    fun isPlausibleRestingBaseline(rrIntervalsMs: List<Int>): Boolean {
        if (rrIntervalsMs.size < 2) return false
        val hr = heartRate(rrIntervalsMs)
        return hr in MIN_RESTING_HR..MAX_RESTING_HR &&
            rmssd(rrIntervalsMs) <= MAX_RESTING_RMSSD_MS &&
            sdnn(rrIntervalsMs) <= MAX_RESTING_SDNN_MS
    }

    /**
     * Compares the rate implied by the intervals against the rate implied by simply counting
     * beats over the recording. They agree when detection is sound and diverge sharply when
     * beats are missed, which no single-metric check catches.
     *
     * @return the ratio of counted rate to interval rate; 1.0 is perfect agreement
     */
    fun detectionConsistency(beatCount: Int, durationMs: Long, rrIntervalsMs: List<Int>): Double {
        val intervalHr = heartRate(rrIntervalsMs)
        if (intervalHr <= 0 || durationMs <= 0L) return 0.0
        val countedHr = beatCount * 60_000.0 / durationMs
        return countedHr / intervalHr
    }

    /**
     * The same plausibility checks on already-computed values, for the windowed-median path
     * where no single interval list exists to hand to [isPlausibleRestingBaseline].
     */
    fun isPlausibleRestingValues(hr: Int, rmssd: Double, sdnn: Double): Boolean =
        hr in MIN_RESTING_HR..MAX_RESTING_HR &&
            rmssd <= MAX_RESTING_RMSSD_MS &&
            sdnn <= MAX_RESTING_SDNN_MS

    /**
     * The moving-capture gate. The resting bounds encode a seated assumption — HR capped at
     * 120 would silently reject a perfectly healthy walking baseline — so Phase B is validated
     * against limits that allow an upright, gently moving, *calm* person. Still bounds, not an
     * absence of them: a walking capture that reads 180 bpm or an RMSSD in the hundreds is
     * detection failure, not exercise.
     */
    fun isPlausibleMovingValues(hr: Int, rmssd: Double, sdnn: Double): Boolean =
        hr in MIN_MOVING_HR..MAX_MOVING_HR &&
            rmssd <= MAX_MOVING_RMSSD_MS &&
            sdnn <= MAX_MOVING_SDNN_MS

    /** Resting bounds, deliberately generous - this rejects impossibilities, not outliers. */
    const val MIN_RESTING_HR = 35
    const val MAX_RESTING_HR = 120
    const val MAX_RESTING_RMSSD_MS = 200.0
    const val MAX_RESTING_SDNN_MS = 200.0

    /** Moving bounds: an upright, calmly walking adult, with headroom but not absurdity. */
    const val MIN_MOVING_HR = 40
    const val MAX_MOVING_HR = 150
    const val MAX_MOVING_RMSSD_MS = 250.0
    const val MAX_MOVING_SDNN_MS = 250.0

    /** How far counted and interval-derived rates may diverge before detection is suspect. */
    const val MIN_DETECTION_CONSISTENCY = 0.80

    private fun successiveDiffs(rrIntervalsMs: List<Int>): List<Double> =
        if (rrIntervalsMs.size < 2) {
            emptyList()
        } else {
            rrIntervalsMs.zipWithNext { a, b -> (b - a).toDouble() }
        }
}

package com.iarinaihos.vret.domain.analysis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Second-order IIR filter section; coefficients follow the Audio EQ Cookbook formulation*/
class Biquad(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double
) {

    /** Applies the filter forwards then backwards, cancelling the phase shift*/
    fun filtfilt(input: DoubleArray): DoubleArray =
        process(process(input).reversedArray()).reversedArray()

    fun process(input: DoubleArray): DoubleArray {
        val output = DoubleArray(input.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in input.indices) {
            val x0 = input[i]
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            output[i] = y0
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
        return output
    }

    companion object {

        /** Band-pass with unity gain at the centre frequency*/
        fun bandPass(samplingHz: Int, lowHz: Double, highHz: Double): Biquad {
            require(samplingHz > 0) { "samplingHz must be positive" }
            val nyquist = samplingHz / 2.0
            // clamp the corners inside the representable band
            val high = highHz.coerceAtMost(nyquist * 0.99)
            val low = lowHz.coerceAtLeast(0.01).coerceAtMost(high * 0.99)

            val centre = kotlin.math.sqrt(low * high)
            val q = centre / (high - low)

            val w0 = 2.0 * PI * centre / samplingHz
            val alpha = sin(w0) / (2.0 * q)
            val cosW0 = cos(w0)

            val a0 = 1.0 + alpha
            return Biquad(
                b0 = alpha / a0,
                b1 = 0.0,
                b2 = -alpha / a0,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha) / a0
            )
        }
    }
}

/** Absolute plausibility limits for RR intervals*/
object BeatPlausibility {

    /** 200 bpm*/
    const val MIN_RR_MS = 300

    /** 30 bpm*/
    const val MAX_RR_MS = 2_000

    fun isPlausible(rrMs: Int): Boolean = rrMs in MIN_RR_MS..MAX_RR_MS

    fun filterPlausible(rrIntervalsMs: List<Int>): List<Int> =
        rrIntervalsMs.filter { isPlausible(it) }
}

/** Rejects intervals whose length matches the walking cadence, on the heart-rate path only.
 * When at least CADENCE_AMBIGUOUS_FRACTION of the intervals match the cadence, nothing is
 * rejected and the result is flagged ambiguous*/
object CadenceFilter {

    class Result(
        val series: RrSeries,
        val rejected: Int,
        /** True when too many intervals matched the cadence and nothing was rejected*/
        val ambiguous: Boolean
    )

    fun apply(
        series: RrSeries,
        cadenceHz: Double,
        tolerance: Double = MotionConfig.CADENCE_TOLERANCE
    ): Result {
        val flat = series.intervals
        if (flat.isEmpty() || cadenceHz <= 0.0) return Result(series, 0, false)

        // checks the step period, the stride period (the wrist fundamental) and the double
        // stride
        val periodsMs = listOf(500.0 / cadenceHz, 1000.0 / cadenceHz, 2000.0 / cadenceHz)
        val locked = flat.map { rr ->
            periodsMs.any { p -> abs(rr - p) <= tolerance * p }
        }
        val lockedCount = locked.count { it }
        if (lockedCount == 0) return Result(series, 0, false)
        if (lockedCount.toDouble() / flat.size >= MotionConfig.CADENCE_AMBIGUOUS_FRACTION) {
            return Result(series, 0, true)
        }

        // a removal splits the run, like a Malik removal
        val segments = mutableListOf<List<Int>>()
        var run = mutableListOf<Int>()
        var index = 0
        for (segment in series.segments) {
            for (rr in segment) {
                if (!locked[index]) {
                    run.add(rr)
                } else if (run.isNotEmpty()) {
                    segments.add(run)
                    run = mutableListOf()
                }
                index++
            }
            // an original gap always ends a run
            if (run.isNotEmpty()) {
                segments.add(run)
                run = mutableListOf()
            }
        }

        return Result(RrSeries(segments), lockedCount, false)
    }
}

/** An interval series split into segments where beats were removed. Successive-difference
 * measures (RMSSD, pNN50) are computed within segments only, never across a gap*/
class RrSeries(val segments: List<List<Int>>) {

    /** Every surviving interval, in order, with the gaps closed up*/
    val intervals: List<Int> = segments.flatten()

    val size: Int get() = intervals.size

    companion object {
        fun contiguous(intervals: List<Int>): RrSeries =
            if (intervals.isEmpty()) RrSeries(emptyList()) else RrSeries(listOf(intervals))
    }
}

/** Rejects intervals that deviate from the median of their neighbours by more than the
 * threshold (Malik's rule)*/
object MalikFilter {

    class Filtered(val series: RrSeries, val rejected: Int)

    /** Rejected intervals are dropped, never interpolated*/
    fun apply(
        intervalsMs: List<Int>,
        neighbours: Int = MotionConfig.MALIK_NEIGHBOURS,
        threshold: Double = MotionConfig.MALIK_THRESHOLD
    ): Filtered {
        // too short for a neighbourhood; left unchanged
        if (intervalsMs.size < 3) return Filtered(RrSeries.contiguous(intervalsMs), 0)

        // all decisions are made against the original series, in one pass
        val keep = BooleanArray(intervalsMs.size) { true }
        for (i in intervalsMs.indices) {
            val local = localMedian(intervalsMs, i, neighbours) ?: continue
            if (local <= 0.0) continue
            if (abs(intervalsMs[i] - local) > threshold * local) keep[i] = false
        }

        val segments = mutableListOf<List<Int>>()
        var run = mutableListOf<Int>()
        for (i in intervalsMs.indices) {
            if (keep[i]) {
                run.add(intervalsMs[i])
            } else if (run.isNotEmpty()) {
                segments.add(run)
                run = mutableListOf()
            }
        }
        if (run.isNotEmpty()) segments.add(run)

        return Filtered(RrSeries(segments), keep.count { !it })
    }

    /** Median of the nearest 2*neighbours intervals, excluding the one under test; the
     * neighbourhood keeps a constant size by walking outward from the index*/
    private fun localMedian(values: List<Int>, index: Int, neighbours: Int): Double? {
        val wanted = neighbours * 2
        val window = ArrayList<Int>(wanted)
        var distance = 1
        while (window.size < wanted && distance < values.size) {
            values.getOrNull(index - distance)?.let { if (window.size < wanted) window.add(it) }
            values.getOrNull(index + distance)?.let { if (window.size < wanted) window.add(it) }
            distance++
        }
        if (window.isEmpty()) return null
        window.sort()
        val n = window.size
        return if (n % 2 == 1) {
            window[n / 2].toDouble()
        } else {
            (window[n / 2 - 1] + window[n / 2]) / 2.0
        }
    }
}

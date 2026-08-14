package com.iarinaihos.vret.domain.analysis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A second-order IIR section, used to band-limit raw sensor signals before beat detection.
 *
 * Coefficients follow the Audio EQ Cookbook formulation, which lets the corner frequencies be
 * derived from whatever sampling rate the watch reports rather than being hardcoded for one
 * rate - ECG arrives at 500 Hz and PPG at 25 Hz.
 */
class Biquad(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double
) {

    /**
     * Applies the filter forwards then backwards. Running it twice cancels the phase shift, so
     * detected peaks stay aligned with the beats that produced them, and doubles the roll-off.
     */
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

        /**
         * Band-pass with unity gain at the centre frequency.
         *
         * @param lowHz lower corner
         * @param highHz upper corner
         */
        fun bandPass(samplingHz: Int, lowHz: Double, highHz: Double): Biquad {
            require(samplingHz > 0) { "samplingHz must be positive" }
            val nyquist = samplingHz / 2.0
            // A corner at or above Nyquist is meaningless; pull it inside the representable band.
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

/**
 * Shared plausibility limits. Intervals outside these bounds are artefacts - movement, a lost
 * optical contact, or a missed beat - and must never reach an HRV calculation, because a single
 * spurious interval swamps RMSSD.
 */
object BeatPlausibility {

    /** 200 bpm. */
    const val MIN_RR_MS = 300

    /** 30 bpm. */
    const val MAX_RR_MS = 2_000

    fun isPlausible(rrMs: Int): Boolean = rrMs in MIN_RR_MS..MAX_RR_MS

    fun filterPlausible(rrIntervalsMs: List<Int>): List<Int> =
        rrIntervalsMs.filter { isPlausible(it) }
}

/**
 * An interval series that remembers where beats were removed.
 *
 * The distinction matters only for the successive-difference measures. Once an interval is
 * dropped, the two intervals that close over the hole were never adjacent, and the difference
 * between them spans a removed beat — it is an artefact of the removal, not a property of the
 * rhythm. RMSSD and pNN50 are built entirely from successive differences, so computing them
 * across a hole would reintroduce exactly the corruption the filter just removed.
 *
 * SDNN and the mean are unaffected: they describe the surviving intervals individually, and a
 * gap costs them nothing but sample size.
 */
class RrSeries(val segments: List<List<Int>>) {

    /** Every surviving interval, in order, with the gaps closed up. */
    val intervals: List<Int> = segments.flatten()

    val size: Int get() = intervals.size

    companion object {
        fun contiguous(intervals: List<Int>): RrSeries =
            if (intervals.isEmpty()) RrSeries(emptyList()) else RrSeries(listOf(intervals))
    }
}

/**
 * Rejects intervals that disagree with their immediate neighbours.
 *
 * The absolute plausibility bounds cannot catch the corruption that actually dominates these
 * recordings, because the anomaly is *relative*. At a resting RR of about 920 ms a missed beat
 * produces roughly 1840 ms and an extra beat roughly 460 ms, and both sit comfortably inside
 * 300-2000 ms. Yet either one, entering a window, moves RMSSD by a factor of six — the measure
 * squares successive differences, so a single rogue interval dominates the whole window.
 *
 * That this is the failure mode was established from the data rather than assumed: corrupt
 * windows showed RMSSD/SDNN clustered at 1.44-1.55, and a single outlier among n good intervals
 * predicts √2 ≈ 1.41, while uniform notch-alternation would predict about 2.0.
 *
 * The comparison is against the local **median**, never the mean. The mean of a neighbourhood is
 * dragged by the very outlier being tested, which is how an artefact hides itself.
 */
object MalikFilter {

    class Filtered(val series: RrSeries, val rejected: Int)

    /**
     * Rejected intervals are dropped, never replaced.
     *
     * Interpolating a plausible value in the hole is the conventional alternative and is wrong
     * here: RMSSD and pNN50 are built from successive differences, so a synthesised interval
     * manufactures the very quantity being measured. It would produce a smooth, confident number
     * describing a beat that did not happen. A gap costs sample size, which is honest; a fabricated
     * interval costs the meaning of the result.
     */
    fun apply(
        intervalsMs: List<Int>,
        neighbours: Int = MotionConfig.MALIK_NEIGHBOURS,
        threshold: Double = MotionConfig.MALIK_THRESHOLD
    ): Filtered {
        // Too short for a neighbourhood to mean anything; leave it alone.
        if (intervalsMs.size < 3) return Filtered(RrSeries.contiguous(intervalsMs), 0)

        // Every decision is made against the original series, in one pass. Removing as we go
        // would let an early rejection reshape the neighbourhood of a later one, making the
        // result depend on the direction of travel.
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

    /**
     * The median of the nearest neighbours, excluding the interval under test.
     *
     * The neighbourhood keeps a constant *size*, walking outward and taking whatever is
     * available rather than a fixed span either side. At the ends of the series a symmetric span
     * would collapse to one or two neighbours, and if one of those happened to be the artefact,
     * it would make up half the sample the median is drawn from — which is precisely how the
     * first interval of a window ended up rejected on the strength of the outlier beside it.
     */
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

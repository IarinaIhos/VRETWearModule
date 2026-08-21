package com.iarinaihos.vret.domain.analysis

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Rolling window of wrist motion, mirroring PpgWindow so the two streams stay comparable
 * by timestamp. Not thread safe; held behind a lock*/
class MotionWindow(
    private val config: MotionConfig = MotionConfig(),
    private val windowMs: Long = DEFAULT_WINDOW_MS
) {

    private val motion = ArrayDeque<Double>()
    private val timestamps = ArrayDeque<Long>()

    val size: Int get() = motion.size

    fun clear() {
        motion.clear()
        timestamps.clear()
    }

    /** Converts each sample to motion = |magnitude(x,y,z)/gravityCounts - 1|, in g above
     * gravity, so the same thresholds apply across devices*/
    fun add(
        x: List<Int>,
        y: List<Int>,
        z: List<Int>,
        startMs: Long,
        endMs: Long
    ) {
        val count = minOf(x.size, y.size, z.size)
        if (count == 0) return

        val span = if (endMs > startMs) endMs - startMs else 0L
        val step = if (count > 1) span.toDouble() / (count - 1) else 0.0

        for (i in 0 until count) {
            val magnitude = sqrt(
                x[i].toDouble() * x[i] + y[i].toDouble() * y[i] + z[i].toDouble() * z[i]
            )
            motion.addLast(abs(magnitude / config.gravityCounts - 1.0))
            timestamps.addLast(startMs + (step * i).roundToInt())
        }
        trim()
    }

    private fun trim() {
        val newest = timestamps.lastOrNull() ?: return
        while (timestamps.isNotEmpty() && newest - timestamps.first() > windowMs) {
            timestamps.removeFirst()
            motion.removeFirst()
        }
    }

    /** Scores the motion inside one PPG window's own time span. Returns null when the span
     * is not covered well enough */
    fun scoreOver(startMs: Long, endMs: Long): MotionScore? {
        if (endMs <= startMs) return null

        val selected = ArrayList<Double>(motion.size)
        for (i in motion.indices) {
            val t = timestamps.elementAt(i)
            if (t in startMs..endMs) selected.add(motion.elementAt(i))
        }
        if (selected.size < MIN_SAMPLES_FOR_SCORE) return null

        val active = selected.count { it > config.mFloor }
        val level = selected.average()
        val spanMs = endMs - startMs
        val effectiveHz = if (spanMs > 0) (selected.size - 1) * 1000.0 / spanMs else 0.0

        return MotionScore(
            motionLevel = level,
            peakLevel = percentile(selected, PEAK_PERCENTILE),
            activeFraction = active.toDouble() / selected.size,
            sampleCount = selected.size,
            spanMs = spanMs,
            // only sought when there is enough movement to carry a rhythm
            cadenceHz = if (level > config.mFloor) {
                MotionSpectrum.dominantCadenceHz(selected, effectiveHz)
            } else {
                null
            }
        )
    }

    private fun percentile(values: List<Double>, fraction: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    companion object {
        /** Longer than the PPG window it serves, so a window's oldest motion is still
         * buffered when the window is scored*/
        const val DEFAULT_WINDOW_MS = 45_000L

        /** Below this, an average describes a handful of samples rather than the window*/
        const val MIN_SAMPLES_FOR_SCORE = 10

        /** Reported for tuning: how bad the worst of the window was, not just its average*/
        const val PEAK_PERCENTILE = 0.90
    }
}

/** Motion during one analysis window: motionLevel is the intensity, activeFraction how much
 * of the window was contaminated*/
data class MotionScore(
    /** Mean motion in g above gravity; drives the confidence weights*/
    val motionLevel: Double,
    /** 90th percentile, in g; reported for threshold tuning, not used in weighting*/
    val peakLevel: Double,
    /** Fraction of samples above the still-wrist floor, 0..1*/
    val activeFraction: Double,
    val sampleCount: Int,
    val spanMs: Long,
    /** Dominant rhythmic frequency of the movement in Hz; lets the HR path reject beats that
     * are really steps. Null when the movement is arrhythmic or too weak*/
    val cadenceHz: Double? = null
)

/** Finds the step rate in wrist motion by autocorrelation; the normalised peak height
 * doubles as a confidence measure*/
object MotionSpectrum {

    fun dominantCadenceHz(samples: List<Double>, hz: Double): Double? {
        // a couple of strides minimum
        if (hz <= 0.0 || samples.size < (hz * 3).toInt()) return null

        val mean = samples.average()
        val centered = DoubleArray(samples.size) { samples[it] - mean }
        var r0 = 0.0
        for (v in centered) r0 += v * v
        if (r0 <= 1e-12) return null

        val minLag = (hz / MotionConfig.MAX_CADENCE_HZ).roundToInt().coerceAtLeast(1)
        val maxLag = (hz / MotionConfig.MIN_CADENCE_HZ).roundToInt()
            .coerceAtMost(centered.size - 1)
        if (maxLag <= minLag) return null

        val correlations = DoubleArray(maxLag - minLag + 1)
        var bestR = 0.0
        for (lag in minLag..maxLag) {
            var r = 0.0
            for (i in 0 until centered.size - lag) r += centered[i] * centered[i + lag]
            r /= r0
            correlations[lag - minLag] = r
            if (r > bestR) bestR = r
        }
        if (bestR < MotionConfig.CADENCE_MIN_AUTOCORR) return null

        // take the smallest strong local peak, not the global maximum
        for (lag in minLag..maxLag) {
            val i = lag - minLag
            val r = correlations[i]
            if (r < SUBHARMONIC_FRACTION * bestR) continue
            val leftLower = i == 0 || correlations[i - 1] <= r
            val rightLower = i == correlations.size - 1 || correlations[i + 1] <= r
            if (leftLower && rightLower) return hz / lag
        }
        return null
    }

    /** How close to the tallest peak the fundamental's own peak must come*/
    private const val SUBHARMONIC_FRACTION = 0.85
}

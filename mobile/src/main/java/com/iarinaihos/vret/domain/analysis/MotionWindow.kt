package com.iarinaihos.vret.domain.analysis

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How much the wrist was moving, over the same spans the PPG windows cover.
 *
 * A deliberate mirror of [PpgWindow]: same batch envelope, same even spreading of samples across
 * the interval the watch reported, same rolling trim. The two streams are only comparable
 * because they are timestamped the same way, and the cheapest way to guarantee that is for the
 * code to look the same.
 *
 * Motion is stored already converted to **g above gravity**, so nothing downstream has to know
 * about sensor counts.
 *
 * Not thread safe; the caller holds it behind a lock, as it does [PpgWindow].
 */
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

    /**
     * Adds one batch, converting each sample to g above gravity.
     *
     * ```
     * motion = | ‖(x, y, z)‖ / gravityCounts − 1 |
     * ```
     *
     * Dividing by the gravity reference before subtracting expresses the result in g rather
     * than in counts, which is what lets one set of thresholds apply across devices. The
     * absolute value is taken because only the magnitude of the disturbance matters — a wrist
     * accelerating downwards is no less in motion than one accelerating upwards.
     */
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

    /**
     * Scores the motion that occurred during one PPG window.
     *
     * Takes the PPG snapshot's own `startMs`/`endMs` rather than scoring "the most recent 30
     * seconds", and that distinction is the whole point. The two streams are batched and
     * delivered independently, so their buffers are never in step; scoring by wall-clock recency
     * would attach one window's motion to a different window's beats, which is precisely the
     * error this design exists to avoid.
     *
     * Returns null when the span is not covered well enough to say anything — an unsupported
     * accelerometer, a dropped channel, or a window older than the motion buffer. Null means
     * "unknown", never "still", and the caller must treat it as such.
     */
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
            // Only sought when there is enough movement to plausibly carry a rhythm; the
            // autocorrelation of a still wrist is noise chasing noise.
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
        /**
         * Longer than the PPG window it serves.
         *
         * A window is scored after its PPG has been collected and analysed, so by then the
         * oldest motion belonging to it is already older than the window length. The margin
         * keeps it in the buffer long enough to be found.
         */
        const val DEFAULT_WINDOW_MS = 45_000L

        /** Below this, an average is describing a handful of samples rather than the window. */
        const val MIN_SAMPLES_FOR_SCORE = 10

        /** Reported for tuning: how bad the worst of the window was, not just its average. */
        const val PEAK_PERCENTILE = 0.90
    }
}

/**
 * What the wrist was doing during one analysis window.
 *
 * [motionLevel] is the intensity and [activeFraction] is how much of the window was
 * contaminated. They answer different questions and a single figure cannot replace both: a
 * brief violent movement and a constant tremor can average the same, while the fraction tells
 * them apart.
 */
data class MotionScore(
    /** Mean motion in g above gravity. Drives the confidence weights. */
    val motionLevel: Double,
    /** 90th percentile, in g. Reported for threshold tuning; not used in weighting. */
    val peakLevel: Double,
    /** Fraction of samples above the still-wrist floor, 0..1. */
    val activeFraction: Double,
    val sampleCount: Int,
    val spanMs: Long,
    /**
     * The dominant rhythmic frequency of the movement, in Hz, when one clearly exists.
     *
     * Walking swings the wrist at the step rate — squarely inside the PPG band-pass, where no
     * filter can separate it from pulse by frequency. Knowing the cadence lets the HR path
     * reject beats that are really steps. Null when the movement is arrhythmic or too weak.
     */
    val cadenceHz: Double? = null
)

/**
 * Finds the step rate in a stretch of wrist motion, by autocorrelation.
 *
 * Autocorrelation rather than a Fourier bin because the question is "is there one dominant
 * period, and what is it?" — a normalised autocorrelation peak answers both at once, and its
 * height is a ready-made confidence measure: rhythmic walking scores far above the
 * [MotionConfig.CADENCE_MIN_AUTOCORR] bar, fidgeting stays below it.
 */
object MotionSpectrum {

    fun dominantCadenceHz(samples: List<Double>, hz: Double): Double? {
        // A couple of strides minimum; less cannot establish periodicity.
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

        /*
         * The *smallest* strong lag, not the strongest lag.
         *
         * A periodic signal correlates with itself at every multiple of its period, and the peak
         * at twice the period is routinely as tall as the one at the period itself — taking the
         * global maximum therefore reports the subharmonic: a 2 Hz walk read as 1 Hz, and the
         * step-period rejection then aimed at the wrong intervals. The fundamental is the first
         * lag that is both a local peak and nearly as strong as the best.
         */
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

    /** How close to the tallest peak the fundamental's own peak must come. */
    private const val SUBHARMONIC_FRACTION = 0.85
}

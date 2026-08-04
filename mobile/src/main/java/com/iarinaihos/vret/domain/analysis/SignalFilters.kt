package com.iarinaihos.vret.domain.analysis

import kotlin.math.PI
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

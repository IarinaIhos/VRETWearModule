package com.iarinaihos.vret.domain.analysis

import kotlin.math.roundToInt

/**
 * R-peak detection over the raw ECG waveform captured during calibration.
 *
 * Follows the classic Pan-Tompkins stages: band-pass, differentiate, square, integrate over a
 * moving window, then pick peaks against a threshold that adapts to the running signal and
 * noise levels. The adaptive threshold is the part that matters clinically - a fixed one fails
 * as soon as amplitude drifts, which it does whenever the patient shifts their finger.
 *
 * Detection runs on the phone rather than the watch because the watch has neither the CPU
 * budget nor a reason to hold 30 seconds of waveform in memory.
 */
object PanTompkins {

    data class Result(
        /** Sample indices of detected beats, in the integrated signal's time frame. */
        val peakIndices: List<Int>,
        /** Intervals between consecutive beats, already plausibility-filtered. */
        val rrIntervalsMs: List<Int>
    ) {
        val beatCount: Int get() = peakIndices.size
    }

    private const val LOW_HZ = 5.0
    private const val HIGH_HZ = 15.0
    private const val INTEGRATION_WINDOW_MS = 150
    private const val REFRACTORY_MS = 200
    private const val LEARNING_WINDOW_MS = 2_000
    private const val THRESHOLD_FRACTION = 0.25
    private const val RUNNING_ESTIMATE_WEIGHT = 0.125

    fun detect(ecgMv: List<Float>, samplingHz: Int): Result {
        if (samplingHz <= 0 || ecgMv.size < samplingHz) return Result(emptyList(), emptyList())

        val integrated = preprocess(ecgMv, samplingHz)
        val peaks = pickPeaks(integrated, samplingHz)

        // The filtering and integration stages delay the signal, but by a constant amount, so
        // the spacing between peaks - which is all HRV needs - is unaffected.
        val intervals = peaks.zipWithNext { a, b ->
            ((b - a) * 1000.0 / samplingHz).roundToInt()
        }

        return Result(peaks, BeatPlausibility.filterPlausible(intervals))
    }

    /** Band-pass, derivative, square, moving-window integration. */
    private fun preprocess(ecgMv: List<Float>, samplingHz: Int): DoubleArray {
        // Remove the DC offset first. Real sensor output is not centred on zero, and filtering
        // an offset signal from a zero-initialised filter state produces a startup transient
        // far larger than any QRS complex - which then drags the adaptive threshold above every
        // real beat and yields no detections at all.
        val mean = ecgMv.average()
        val raw = DoubleArray(ecgMv.size) { ecgMv[it] - mean }
        val filtered = Biquad.bandPass(samplingHz, LOW_HZ, HIGH_HZ).filtfilt(raw)

        // Five-point derivative: emphasises the steep QRS slope over slower P and T waves.
        val derivative = DoubleArray(filtered.size)
        for (i in filtered.indices) {
            val xm2 = filtered.getOrElse(i - 2) { 0.0 }
            val xm1 = filtered.getOrElse(i - 1) { 0.0 }
            val xp1 = filtered.getOrElse(i + 1) { 0.0 }
            val xp2 = filtered.getOrElse(i + 2) { 0.0 }
            derivative[i] = (2 * xp2 + xp1 - xm1 - 2 * xm2) / 8.0
        }

        // Squaring makes everything positive and exaggerates the large QRS deflections.
        val squared = DoubleArray(derivative.size) { derivative[it] * derivative[it] }

        val windowSamples = (INTEGRATION_WINDOW_MS * samplingHz / 1000).coerceAtLeast(1)
        return movingAverage(squared, windowSamples)
    }

    private fun movingAverage(input: DoubleArray, window: Int): DoubleArray {
        val output = DoubleArray(input.size)
        var runningSum = 0.0
        for (i in input.indices) {
            runningSum += input[i]
            if (i >= window) runningSum -= input[i - window]
            output[i] = runningSum / minOf(i + 1, window)
        }
        return output
    }

    /**
     * Peak selection with running signal (SPKI) and noise (NPKI) estimates. Candidates above the
     * threshold raise the signal estimate; those below raise the noise estimate, so the bar
     * tracks the recording instead of being fixed.
     */
    private fun pickPeaks(integrated: DoubleArray, samplingHz: Int): List<Int> {
        val refractorySamples = (REFRACTORY_MS * samplingHz / 1000).coerceAtLeast(1)
        val learningSamples = minOf(
            (LEARNING_WINDOW_MS * samplingHz / 1000).coerceAtLeast(1),
            integrated.size
        )

        // Percentiles rather than max and mean: a single artefact in the learning window would
        // otherwise define the signal level and suppress every genuine beat thereafter.
        val learning = integrated.copyOfRange(0, learningSamples).sortedArray()
        var signalEstimate = learning[((learning.size - 1) * 0.98).toInt()]
        var noiseEstimate = learning[((learning.size - 1) * 0.50).toInt()]
        if (signalEstimate <= noiseEstimate) return emptyList()

        var threshold = noiseEstimate + THRESHOLD_FRACTION * (signalEstimate - noiseEstimate)

        val peaks = mutableListOf<Int>()
        for (i in 1 until integrated.size - 1) {
            val value = integrated[i]
            // Local maximum only.
            if (value < integrated[i - 1] || value < integrated[i + 1]) continue

            if (value > threshold) {
                val previous = peaks.lastOrNull()
                if (previous != null && i - previous < refractorySamples) {
                    // Same QRS complex seen twice; keep whichever sample is larger.
                    if (value > integrated[previous]) peaks[peaks.lastIndex] = i
                    continue
                }
                peaks.add(i)
                signalEstimate = RUNNING_ESTIMATE_WEIGHT * value +
                    (1 - RUNNING_ESTIMATE_WEIGHT) * signalEstimate
            } else {
                noiseEstimate = RUNNING_ESTIMATE_WEIGHT * value +
                    (1 - RUNNING_ESTIMATE_WEIGHT) * noiseEstimate
            }
            threshold = noiseEstimate + THRESHOLD_FRACTION * (signalEstimate - noiseEstimate)
        }
        return peaks
    }
}

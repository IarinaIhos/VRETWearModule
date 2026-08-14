package com.iarinaihos.vret.domain.analysis

import kotlin.math.roundToInt

/**
 * Beat detection over the PPG green channel during the exposure session.
 *
 * PPG is a smoother, noisier signal than ECG and sits on a large drifting DC offset, so raw
 * local maxima are not usable: the dicrotic notch alone would double the apparent beat rate and
 * halve the reported RMSSD. Band-passing to the plausible heart-rate range removes both the
 * drift and the notch before peaks are picked.
 *
 * Samples the sensor flagged as poor quality are excluded rather than interpolated - an invented
 * sample would become an invented beat, and therefore an invented anxiety reading.
 */
object PpgBeatDetector {

    data class Result(
        val peakIndices: List<Int>,
        /** Surviving intervals, flattened. Gaps are closed up; [series] remembers where. */
        val rrIntervalsMs: List<Int>,
        /** Fraction of input samples the sensor marked usable, 0..1. */
        val signalQuality: Float,
        /** The same intervals, but carrying where beats were removed. */
        val series: RrSeries = RrSeries.contiguous(rrIntervalsMs),
        /** What survived the absolute bounds, before the local-median rule. Diagnostic only. */
        val intervalsBeforeMalik: List<Int> = rrIntervalsMs,
        val rejectedByMalik: Int = 0
    ) {
        val hasUsableBeats: Boolean get() = rrIntervalsMs.size >= MIN_INTERVALS_FOR_HRV
    }

    /** 30 bpm - below the plausible band, so slow baseline wander is filtered out. */
    private const val LOW_HZ = 0.5

    /** 240 bpm - above any plausible heart rate, so high-frequency noise is filtered out. */
    private const val HIGH_HZ = 4.0

    private const val REFRACTORY_MS = 300
    private const val THRESHOLD_FRACTION = 0.35
    private const val THRESHOLD_PERCENTILE = 0.90

    /** RMSSD over fewer intervals than this is too unstable to act on. */
    const val MIN_INTERVALS_FOR_HRV = 5

    /** Status values the Samsung PPG tracker reports for a usable green sample. */
    private const val STATUS_OK = 0

    /**
     * @param green raw green-channel counts
     * @param greenStatus per-sample status; empty means "no status reported", treated as usable
     * @param samplingHz effective rate, derived from real packet timestamps by the caller
     */
    fun detect(
        green: List<Int>,
        greenStatus: List<Int> = emptyList(),
        samplingHz: Int,
        malikNeighbours: Int = MotionConfig.MALIK_NEIGHBOURS,
        malikThreshold: Double = MotionConfig.MALIK_THRESHOLD
    ): Result {
        if (samplingHz <= 0 || green.size < samplingHz) {
            return Result(emptyList(), emptyList(), 0f)
        }

        val usable = usableMask(green.size, greenStatus)
        val quality = usable.count { it }.toFloat() / usable.size

        // Too much of the window is junk to trust anything derived from it.
        if (quality < MIN_QUALITY) return Result(emptyList(), emptyList(), quality)

        // The green channel rides on a DC offset of well over a million counts. Filtering that
        // directly makes the filter's zero-initial-state startup transient dwarf the pulse
        // itself, so the offset is removed first.
        val mean = green.average()
        val prepared = DoubleArray(green.size) { green[it] - mean }
        val filtered = Biquad.bandPass(samplingHz, LOW_HZ, HIGH_HZ).filtfilt(prepared)

        val peaks = pickPeaks(filtered, usable, samplingHz)

        // Intervals are measured between interpolated peak positions, not sample indices.
        // At 25 Hz a sample is 40 ms apart, so integer peak positions quantise every
        // beat-to-beat difference to a multiple of 40 ms. Since RMSSD squares those
        // differences, the quantisation swamps a genuine resting variability of ~20 ms and
        // inflates the figure several-fold.
        val refined = peaks.map { refinePeakPosition(filtered, it) }
        val intervals = refined.zipWithNext { a, b ->
            ((b - a) * 1000.0 / samplingHz).roundToInt()
        }

        /*
         * Two filters, in this order, because they catch different things.
         *
         * The absolute bounds reject intervals no heart produces. The local-median rule then
         * rejects intervals that are individually plausible but disagree with their neighbours —
         * a missed beat at roughly twice the local rate, or an extra one at roughly half. Those
         * sit well inside the absolute band and are the corruption that actually dominates at
         * rest, so the second pass is where most of the work happens.
         */
        val plausible = BeatPlausibility.filterPlausible(intervals)
        val deArtefacted = MalikFilter.apply(plausible, malikNeighbours, malikThreshold)

        return Result(
            peakIndices = peaks,
            rrIntervalsMs = deArtefacted.series.intervals,
            signalQuality = quality,
            series = deArtefacted.series,
            intervalsBeforeMalik = plausible,
            rejectedByMalik = deArtefacted.rejected
        )
    }

    /**
     * Fraction of samples that must be sensor-approved before the window is analysed at all.
     * Set above one half deliberately: an HRV figure derived from a window where a large
     * minority of samples are flagged bad looks like data but is not, and it would drive the
     * therapist's alerts.
     */
    private const val MIN_QUALITY = 0.6f

    private fun usableMask(size: Int, greenStatus: List<Int>): BooleanArray =
        if (greenStatus.size != size) {
            // No usable per-sample status; fall back to accepting everything.
            BooleanArray(size) { true }
        } else {
            BooleanArray(size) { greenStatus[it] == STATUS_OK }
        }

    private fun pickPeaks(
        filtered: DoubleArray,
        usable: BooleanArray,
        samplingHz: Int
    ): List<Int> {
        val refractorySamples = (REFRACTORY_MS * samplingHz / 1000).coerceAtLeast(1)

        // A high percentile rather than the maximum: any residual filter edge transient or
        // movement spike would otherwise set the bar above every real pulse.
        val reference = percentile(filtered, THRESHOLD_PERCENTILE)
        if (reference <= 0.0) return emptyList()
        val threshold = reference * THRESHOLD_FRACTION

        val peaks = mutableListOf<Int>()
        for (i in 1 until filtered.size - 1) {
            if (!usable[i]) continue
            val value = filtered[i]
            if (value < threshold) continue
            if (value < filtered[i - 1] || value < filtered[i + 1]) continue

            val previous = peaks.lastOrNull()
            if (previous != null && i - previous < refractorySamples) {
                if (value > filtered[previous]) peaks[peaks.lastIndex] = i
                continue
            }
            peaks.add(i)
        }
        return peaks
    }

    /**
     * Locates the true maximum between samples by fitting a parabola through the detected peak
     * and its two neighbours.
     *
     * A pulse peak almost never falls exactly on a sample. Three points around a smooth maximum
     * define a parabola whose vertex estimates where the real peak lies, recovering timing
     * precision far finer than the sampling interval - which is what makes RMSSD meaningful at
     * 25 Hz.
     *
     * @return the peak position in fractional samples
     */
    private fun refinePeakPosition(signal: DoubleArray, index: Int): Double {
        if (index <= 0 || index >= signal.size - 1) return index.toDouble()

        val previous = signal[index - 1]
        val peak = signal[index]
        val next = signal[index + 1]

        // Zero denominator means the three points are collinear, so there is no vertex to find.
        val denominator = previous - 2 * peak + next
        if (denominator == 0.0) return index.toDouble()

        val offset = 0.5 * (previous - next) / denominator
        // A true local maximum always yields an offset within half a sample; anything larger
        // indicates numerical trouble rather than a better estimate.
        return index + offset.coerceIn(-0.5, 0.5)
    }

    private fun percentile(values: DoubleArray, fraction: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sortedArray()
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }
}

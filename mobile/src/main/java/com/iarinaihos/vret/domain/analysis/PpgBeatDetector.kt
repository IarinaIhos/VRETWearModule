package com.iarinaihos.vret.domain.analysis

import kotlin.math.roundToInt

/** Beat detection over the PPG green channel: band-pass filtering, adaptive peak picking,
 * sub-sample peak refinement, then interval filtering*/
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

    /** 30 bpm*/
    private const val LOW_HZ = 0.5

    /** 240 bpm*/
    private const val HIGH_HZ = 4.0

    /**
     * Default minimum spacing between beats. Deliberately permissive — 200 bpm — because with
     * no baseline there is nothing better to assume. See [refractoryFromBaseline] for the
     * session-time value.
     */
    const val REFRACTORY_MS = 300

    /**
     * Ceiling for the baseline-derived refractory: 400 ms keeps genuine beats detectable up
     * to 150 bpm even for a patient whose resting rate is slow. Raising this trades exposure
     * headroom for artefact rejection — a VRET session can legitimately reach well above the
     * resting rate.
     */
    const val MAX_REFRACTORY_MS = 400

    private const val THRESHOLD_FRACTION = 0.35
    private const val THRESHOLD_PERCENTILE = 0.90

    /** Minimum intervals required to compute HRV*/
    const val MIN_INTERVALS_FOR_HRV = 5

    /** Status value the Samsung PPG tracker reports for a usable green sample*/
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
        malikThreshold: Double = MotionConfig.MALIK_THRESHOLD,
        refractoryMs: Int = REFRACTORY_MS
    ): Result {
        if (samplingHz <= 0 || green.size < samplingHz) {
            return Result(emptyList(), emptyList(), 0f)
        }

        val usable = usableMask(green.size, greenStatus)
        val quality = usable.count { it }.toFloat() / usable.size

        if (quality < MIN_QUALITY) return Result(emptyList(), emptyList(), quality)

        // remove the DC offset before filtering
        val mean = green.average()
        val prepared = DoubleArray(green.size) { green[it] - mean }
        val filtered = Biquad.bandPass(samplingHz, LOW_HZ, HIGH_HZ).filtfilt(prepared)

        val peaks = pickPeaks(filtered, usable, samplingHz, refractoryMs)

        // intervals are measured between fractional peak positions
        val refined = peaks.map { refinePeakPosition(filtered, it) }
        val intervals = refined.zipWithNext { a, b ->
            ((b - a) * 1000.0 / samplingHz).roundToInt()
        }

        // absolute plausibility bounds, then the local-median artefact filter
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

    /** Minimum fraction of sensor-approved samples required to analyse a window*/
    private const val MIN_QUALITY = 0.6f

    private fun usableMask(size: Int, greenStatus: List<Int>): BooleanArray =
        if (greenStatus.size != size) {
            // no per-sample status; accept everything
            BooleanArray(size) { true }
        } else {
            BooleanArray(size) { greenStatus[it] == STATUS_OK }
        }

    /**
     * The session-time refractory, derived from this patient's own resting rhythm.
     *
     * The dicrotic notch trails the systolic peak at roughly a third to half of the beat
     * period, which is exactly where a fixed 300 ms refractory stops protecting a slow
     * resting heart: at 66 bpm the notch lands ~350–450 ms after the peak, clears the
     * refractory, and every beat counted twice turns RMSSD into noise pinned high. Half the
     * calibrated mean RR keeps the notch inside the dead zone; the clamp keeps the dead zone
     * from swallowing genuine beats when the patient's rate rises under exposure.
     */
    fun refractoryFromBaseline(baselineMeanRrMs: Double): Int =
        if (baselineMeanRrMs <= 0.0) {
            REFRACTORY_MS
        } else {
            (baselineMeanRrMs * 0.5).roundToInt().coerceIn(REFRACTORY_MS, MAX_REFRACTORY_MS)
        }

    private fun pickPeaks(
        filtered: DoubleArray,
        usable: BooleanArray,
        samplingHz: Int,
        refractoryMs: Int
    ): List<Int> {
        val refractorySamples = (refractoryMs * samplingHz / 1000).coerceAtLeast(1)

        // threshold relative to the 90th percentile of the filtered signal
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

    /** Estimates the peak position between samples by fitting a parabola through the detected
     * peak and its two neighbours. Returns the position in fractional samples*/
    private fun refinePeakPosition(signal: DoubleArray, index: Int): Double {
        if (index <= 0 || index >= signal.size - 1) return index.toDouble()

        val previous = signal[index - 1]
        val peak = signal[index]
        val next = signal[index + 1]

        // collinear points have no vertex
        val denominator = previous - 2 * peak + next
        if (denominator == 0.0) return index.toDouble()

        val offset = 0.5 * (previous - next) / denominator
        // a true local maximum yields an offset within half a sample
        return index + offset.coerceIn(-0.5, 0.5)
    }

    private fun percentile(values: DoubleArray, fraction: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sortedArray()
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }
}

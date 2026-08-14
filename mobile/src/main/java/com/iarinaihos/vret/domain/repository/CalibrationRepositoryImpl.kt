package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.domain.analysis.BeatPlausibility
import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.PanTompkins
import com.iarinaihos.vret.domain.analysis.PpgBeatDetector
import com.iarinaihos.vret.domain.model.CalibrationProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CalibrationRepositoryImpl : CalibrationRepository {

    private val _calibrationProfile = MutableStateFlow<CalibrationProfile?>(null)
    override val calibrationProfile: StateFlow<CalibrationProfile?> =
        _calibrationProfile.asStateFlow()

    private val _calibrationWaveform = MutableStateFlow<List<Float>>(emptyList())
    override val calibrationWaveform: StateFlow<List<Float>> = _calibrationWaveform.asStateFlow()

    private val _calibrationRrIntervals = MutableStateFlow<List<Int>>(emptyList())
    override val calibrationRrIntervals: StateFlow<List<Int>> =
        _calibrationRrIntervals.asStateFlow()

    override fun hasValidProfile(): Boolean = _calibrationProfile.value != null

    override fun reset() {
        _calibrationProfile.value = null
        _calibrationWaveform.value = emptyList()
        _calibrationRrIntervals.value = emptyList()
    }

    override suspend fun computeFromEcg(ecgMv: List<Float>, samplingHz: Int): Boolean {
        logWaveformStats(ecgMv, samplingHz)

        val detection = PanTompkins.detect(ecgMv, samplingHz)
        val rrIntervals = detection.rrIntervalsMs
        Log.i(
            TAG,
            "R-peak detection: ${detection.beatCount} peaks, " +
                "${rrIntervals.size} plausible intervals"
        )

        // Too few beats cannot describe a resting baseline, and accepting them would make
        // every session threshold derived from it meaningless.
        if (rrIntervals.size < MIN_INTERVALS) {
            Log.w(
                TAG,
                "Calibration rejected: only ${rrIntervals.size} usable intervals " +
                    "from ${ecgMv.size} samples"
            )
            _calibrationWaveform.value = ecgMv
            return false
        }

        _calibrationWaveform.value = ecgMv
        _calibrationRrIntervals.value = rrIntervals
        _calibrationProfile.value = CalibrationProfile(
            baselineRmssd = HrvMetrics.rmssd(rrIntervals),
            baselineMeanRR = HrvMetrics.meanRr(rrIntervals),
            baselinePnn50 = HrvMetrics.pnn50(rrIntervals),
            baselineSdnn = HrvMetrics.sdnn(rrIntervals),
            baselineHr = HrvMetrics.heartRate(rrIntervals),
            beatCount = detection.beatCount,
            samplingHz = samplingHz,
            timestampMs = System.currentTimeMillis()
        )
        Log.i(TAG, "Baseline established: ${_calibrationProfile.value}")
        return true
    }

    override suspend fun computeFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int
    ): Boolean {
        logPpgStats(green, greenStatus)

        val detection = PpgBeatDetector.detect(green, greenStatus, samplingHz)
        val rrIntervals = detection.rrIntervalsMs
        Log.i(
            TAG,
            "PPG baseline detection: ${green.size} samples at $samplingHz Hz, " +
                "${detection.peakIndices.size} beats, " +
                "${detection.intervalsBeforeMalik.size} plausible intervals, " +
                "${detection.rejectedByMalik} rejected as artefacts, " +
                "${rrIntervals.size} usable, " +
                "quality %.0f%%".format(detection.signalQuality * 100)
        )

        if (rrIntervals.size < MIN_INTERVALS) {
            Log.w(TAG, "PPG calibration rejected: only ${rrIntervals.size} usable intervals")
            return false
        }

        // A baseline is the reference every session threshold is measured against, so a bad
        // one is worse than none: it produces confident, permanent, wrong alerts.
        val durationMs = green.size * 1000L / samplingHz.coerceAtLeast(1)
        val consistency = HrvMetrics.detectionConsistency(
            beatCount = detection.peakIndices.size,
            durationMs = durationMs,
            rrIntervalsMs = rrIntervals
        )
        if (consistency < HrvMetrics.MIN_DETECTION_CONSISTENCY) {
            // Counting beats over the recording disagrees with the rate the intervals imply,
            // which means beats were missed and the surviving "intervals" span several of them.
            Log.w(
                TAG,
                "PPG calibration rejected: detection consistency %.2f - ".format(consistency) +
                    "${detection.peakIndices.size} beats in ${durationMs / 1000}s does not " +
                    "match ${HrvMetrics.heartRate(rrIntervals)} bpm from intervals"
            )
            return false
        }
        if (!HrvMetrics.isPlausibleRestingBaseline(rrIntervals)) {
            Log.w(
                TAG,
                "PPG calibration rejected: implausible resting values - " +
                    "hr=${HrvMetrics.heartRate(rrIntervals)}, " +
                    "rmssd=%.1f, sdnn=%.1f".format(
                        HrvMetrics.rmssd(rrIntervals), HrvMetrics.sdnn(rrIntervals)
                    )
            )
            return false
        }

        _calibrationRrIntervals.value = rrIntervals
        _calibrationProfile.value = CalibrationProfile(
            baselineRmssd = HrvMetrics.rmssd(rrIntervals),
            baselineMeanRR = HrvMetrics.meanRr(rrIntervals),
            baselinePnn50 = HrvMetrics.pnn50(rrIntervals),
            baselineSdnn = HrvMetrics.sdnn(rrIntervals),
            baselineHr = HrvMetrics.heartRate(rrIntervals),
            beatCount = detection.peakIndices.size,
            samplingHz = samplingHz,
            timestampMs = System.currentTimeMillis()
        ).copy(
            // Gap-aware, so a baseline is never built from a difference spanning a removed beat.
            // The baseline is the reference every session threshold is judged against, which
            // makes it the worst possible place to let one artefact through.
            baselineRmssd = HrvMetrics.rmssd(detection.series),
            baselinePnn50 = HrvMetrics.pnn50(detection.series)
        )
        Log.i(TAG, "Baseline established from PPG: ${_calibrationProfile.value}")
        return true
    }

    /**
     * A pulse should appear as a clear oscillation once the DC offset is removed. If the
     * amplitude is negligible, or the values never change, the problem is acquisition rather
     * than detection - and only the raw numbers distinguish the two.
     */
    private fun logPpgStats(green: List<Int>, greenStatus: List<Int>) {
        if (green.isEmpty()) {
            Log.w(TAG, "PPG green channel is empty")
            return
        }
        val mean = green.average()
        val min = green.min()
        val max = green.max()
        // Parenthesised: without it `.format` applies only to the final literal, which carries
        // no placeholder, and the log prints "mean=%.0f" instead of the value.
        Log.i(
            TAG,
            ("PPG green: ${green.size} samples, min=$min max=$max mean=%.0f, " +
                "peak-to-peak=${max - min}, distinct=${green.distinct().size}, " +
                "statusEntries=${greenStatus.size} " +
                "statusValues=${greenStatus.distinct().take(5)}").format(mean)
        )
        val middle = green.size / 2
        Log.i(
            TAG,
            "PPG middle: " + green.subList(middle, minOf(middle + 30, green.size))
                .joinToString()
        )
    }

    /**
     * Real sensor output differs from synthetic signals in ways that are invisible until you
     * look - most importantly a DC offset. Logging the actual range makes the next failure
     * diagnosable from a log rather than by guesswork.
     */
    private fun logWaveformStats(ecgMv: List<Float>, samplingHz: Int) {
        if (ecgMv.isEmpty()) {
            Log.w(TAG, "ECG waveform is empty")
            return
        }
        val mean = ecgMv.average()
        val min = ecgMv.min()
        val max = ecgMv.max()
        val zeroes = ecgMv.count { it == 0f }
        // Samples equal to the extremes indicate the amplifier is railed, which happens when
        // the electrode circuit is open rather than when the signal is genuinely that large.
        val railed = ecgMv.count { it == max || it == min }
        Log.i(
            TAG,
            "ECG waveform: ${ecgMv.size} samples at $samplingHz Hz, " +
                "min=%.2f max=%.2f mean=%.2f, %d zeroes, %d railed".format(
                    min, max, mean, zeroes, railed
                )
        )

        // The middle of the recording is far more representative than the start, which always
        // contains a settling transient.
        val middle = ecgMv.size / 2
        Log.i(
            TAG,
            "ECG middle second: " +
                ecgMv.subList(middle, minOf(middle + 25, ecgMv.size))
                    .joinToString { "%.1f".format(it) }
        )
    }

    companion object {
        /** Roughly 15 seconds of a resting rhythm. */
        const val MIN_INTERVALS = 15
        private const val TAG = "VRET"
    }
}

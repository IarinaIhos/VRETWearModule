package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.domain.analysis.BeatPlausibility
import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.MotionConfidence
import com.iarinaihos.vret.domain.analysis.MotionConfig
import com.iarinaihos.vret.domain.analysis.PanTompkins
import com.iarinaihos.vret.domain.analysis.PpgBeatDetector
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.MotionCalibration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CalibrationRepositoryImpl : CalibrationRepository {

    private val _calibrationProfile = MutableStateFlow<CalibrationProfile?>(null)
    override val calibrationProfile: StateFlow<CalibrationProfile?> =
        _calibrationProfile.asStateFlow()

    private val _motionCalibration = MutableStateFlow<MotionCalibration?>(null)
    override val motionCalibration: StateFlow<MotionCalibration?> =
        _motionCalibration.asStateFlow()

    private val _calibrationWaveform = MutableStateFlow<List<Float>>(emptyList())
    override val calibrationWaveform: StateFlow<List<Float>> = _calibrationWaveform.asStateFlow()

    private val _calibrationRrIntervals = MutableStateFlow<List<Int>>(emptyList())
    override val calibrationRrIntervals: StateFlow<List<Int>> =
        _calibrationRrIntervals.asStateFlow()

    override fun hasValidProfile(): Boolean = _calibrationProfile.value != null

    override fun reset() {
        _calibrationProfile.value = null
        _motionCalibration.value = null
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

    override suspend fun computeRestingFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        stillLevelG: Double?,
        mFloorG: Double?
    ): Boolean {
        logPpgStats(green, greenStatus)
        val medians = windowedMedians(green, greenStatus, samplingHz, "resting") ?: return false

        if (!HrvMetrics.isPlausibleRestingValues(medians.hr, medians.rmssd, medians.sdnn)) {
            Log.w(
                TAG,
                "Windowed resting baseline rejected: implausible medians - hr=${medians.hr}, " +
                    "rmssd=%.1f, sdnn=%.1f".format(medians.rmssd, medians.sdnn)
            )
            return false
        }

        _calibrationRrIntervals.value = medians.reviewIntervals
        _calibrationProfile.value = CalibrationProfile(
            baselineRmssd = medians.rmssd,
            baselineMeanRR = medians.meanRr,
            baselinePnn50 = medians.pnn50,
            baselineSdnn = medians.sdnn,
            baselineHr = medians.hr,
            beatCount = medians.totalBeats,
            samplingHz = samplingHz,
            timestampMs = System.currentTimeMillis()
        )
        // Motion figures only when the accelerometer actually supplied any: absent data must
        // not masquerade as a measured floor of zero.
        if (stillLevelG != null && mFloorG != null) {
            _motionCalibration.value = MotionCalibration(
                mFloorG = mFloorG,
                stillLevelG = stillLevelG
            )
        }
        Log.i(TAG, "Baseline established from windowed PPG: ${_calibrationProfile.value}")
        return true
    }

    override suspend fun computeMovingFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        movingLevelG: Double?
    ): Boolean {
        val resting = _calibrationProfile.value ?: run {
            Log.w(TAG, "Moving calibration attempted with no resting baseline; ignoring")
            return false
        }
        logPpgStats(green, greenStatus)
        val medians = windowedMedians(green, greenStatus, samplingHz, "moving") ?: return false

        if (!HrvMetrics.isPlausibleMovingValues(medians.hr, medians.rmssd, medians.sdnn)) {
            Log.w(
                TAG,
                "Moving baseline rejected: implausible medians - hr=${medians.hr}, " +
                    "rmssd=%.1f, sdnn=%.1f".format(medians.rmssd, medians.sdnn)
            )
            return false
        }

        val movingProfile = CalibrationProfile(
            baselineRmssd = medians.rmssd,
            baselineMeanRR = medians.meanRr,
            baselinePnn50 = medians.pnn50,
            baselineSdnn = medians.sdnn,
            baselineHr = medians.hr,
            beatCount = medians.totalBeats,
            samplingHz = samplingHz,
            timestampMs = System.currentTimeMillis()
        )
        val artefact = if (resting.baselineRmssd > 0.0) {
            (movingProfile.baselineRmssd - resting.baselineRmssd) / resting.baselineRmssd * 100.0
        } else {
            null
        }

        // Extends whatever Phase A recorded rather than replacing it; a Phase B run on a session
        // whose accelerometer failed during Phase A still stores its own figures.
        val existing = _motionCalibration.value
        _motionCalibration.value = MotionCalibration(
            mFloorG = existing?.mFloorG ?: MotionConfig.M_FLOOR,
            stillLevelG = existing?.stillLevelG ?: 0.0,
            movingLevelG = movingLevelG ?: existing?.movingLevelG,
            movingProfile = movingProfile,
            artefactPercent = artefact
        )
        Log.i(
            TAG,
            ("Moving baseline established: rmssd=%.1f hr=%d, artefact %s%% against resting " +
                "rmssd=%.1f").format(
                movingProfile.baselineRmssd,
                movingProfile.baselineHr,
                artefact?.let { "%+.0f".format(it) } ?: "n/a",
                resting.baselineRmssd
            )
        )
        return true
    }

    /**
     * Median per-metric over sliding 30-second windows — the session's own estimator, applied
     * to the calibration capture.
     *
     * Each window passes the same machinery a live window does: detection, the Malik artefact
     * filter, and the quality terms. Windows the session would distrust are excluded before the
     * median is taken, and the median itself shrugs off the few that slip through. Both guards
     * exist because the baseline is the one number that corrupts *every* later reading if it is
     * wrong.
     */
    private fun windowedMedians(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        label: String
    ): WindowedMedians? {
        val windowSamples = MotionConfig.WINDOW_SECONDS * samplingHz
        val stride = WINDOW_STRIDE_SECONDS * samplingHz
        if (samplingHz <= 0 || green.size < windowSamples || stride <= 0) {
            Log.w(TAG, "$label capture too short for windowed analysis: ${green.size} samples")
            return null
        }
        val windowMs = MotionConfig.WINDOW_SECONDS * 1_000L
        val config = MotionConfig()

        val rmssds = mutableListOf<Double>()
        val sdnns = mutableListOf<Double>()
        val pnn50s = mutableListOf<Double>()
        val meanRrs = mutableListOf<Double>()
        var reviewIntervals: List<Int> = emptyList()
        var totalBeats = 0
        var total = 0

        var start = 0
        while (start + windowSamples <= green.size) {
            total++
            val g = green.subList(start, start + windowSamples)
            val s = if (greenStatus.size == green.size) {
                greenStatus.subList(start, start + windowSamples)
            } else {
                emptyList()
            }
            val detection = PpgBeatDetector.detect(g, s, samplingHz)
            val intervals = detection.rrIntervalsMs

            if (intervals.size >= PpgBeatDetector.MIN_INTERVALS_FOR_HRV) {
                val rmssd = HrvMetrics.rmssd(detection.series)
                val sdnn = HrvMetrics.sdnn(intervals)
                val consistency = HrvMetrics.detectionConsistency(
                    beatCount = detection.peakIndices.size,
                    durationMs = windowMs,
                    rrIntervalsMs = intervals
                )
                val quality = MotionConfidence.qualityWeight(consistency, rmssd, sdnn, config)
                if (quality >= WINDOW_QUALITY_MIN) {
                    rmssds.add(rmssd)
                    sdnns.add(sdnn)
                    pnn50s.add(HrvMetrics.pnn50(detection.series))
                    meanRrs.add(HrvMetrics.meanRr(intervals))
                    totalBeats += intervals.size
                    // The longest usable window's intervals feed the review chart.
                    if (intervals.size > reviewIntervals.size) reviewIntervals = intervals
                }
            }
            start += stride
        }

        Log.i(
            TAG,
            "Windowed $label baseline: ${rmssds.size} usable of $total windows " +
                "(quality >= $WINDOW_QUALITY_MIN)"
        )
        if (rmssds.size < MIN_USABLE_WINDOWS) {
            Log.w(
                TAG,
                "$label baseline rejected: only ${rmssds.size} usable windows of " +
                    "$MIN_USABLE_WINDOWS needed"
            )
            return null
        }

        val meanRr = median(meanRrs)
        return WindowedMedians(
            rmssd = median(rmssds),
            sdnn = median(sdnns),
            pnn50 = median(pnn50s),
            meanRr = meanRr,
            hr = if (meanRr > 0.0) (60_000.0 / meanRr).toInt() else 0,
            totalBeats = totalBeats,
            reviewIntervals = reviewIntervals
        )
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
    }

    private data class WindowedMedians(
        val rmssd: Double,
        val sdnn: Double,
        val pnn50: Double,
        val meanRr: Double,
        val hr: Int,
        val totalBeats: Int,
        val reviewIntervals: List<Int>
    )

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

        /** Matches the session's stride closely enough; 2 s over 120 s gives ~45 windows. */
        const val WINDOW_STRIDE_SECONDS = 2

        /**
         * A window must be one the session itself would mostly trust before it may vote.
         * Below half, it is exactly the corrupted-window case the median exists to survive,
         * and letting it vote anyway would waste that robustness on self-inflicted noise.
         */
        const val WINDOW_QUALITY_MIN = 0.5

        /** Fewer usable windows than this cannot support a median worth calling a baseline. */
        const val MIN_USABLE_WINDOWS = 12

        private const val TAG = "VRET"
    }
}

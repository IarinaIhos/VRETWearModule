package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.MotionConfidence
import com.iarinaihos.vret.domain.analysis.MotionConfig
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

    private val _calibrationRrIntervals = MutableStateFlow<List<Int>>(emptyList())
    override val calibrationRrIntervals: StateFlow<List<Int>> =
        _calibrationRrIntervals.asStateFlow()

    override fun hasValidProfile(): Boolean = _calibrationProfile.value != null

    override fun reset() {
        _calibrationProfile.value = null
        _motionCalibration.value = null
        _calibrationRrIntervals.value = emptyList()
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
        // Motion figures only when the accelerometer supplied any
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

    // Median per metric over sliding 30-second windows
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

    private fun logPpgStats(green: List<Int>, greenStatus: List<Int>) {
        if (green.isEmpty()) {
            Log.w(TAG, "PPG green channel is empty")
            return
        }
        val mean = green.average()
        val min = green.min()
        val max = green.max()
        Log.i(
            TAG,
            ("PPG green: ${green.size} samples, min=$min max=$max mean=%.0f, " +
                "peak-to-peak=${max - min}, distinct=${green.distinct().size}, " +
                "statusEntries=${greenStatus.size} " +
                "statusValues=${greenStatus.distinct().take(5)}").format(mean)
        )
    }

    companion object {
        /** Matches the session's stride closely enough; 2 s over 120 s gives ~45 windows */
        const val WINDOW_STRIDE_SECONDS = 2

        /** A window must be one the session itself would trust before it may vote — the
         * shared gate, so baseline and live figures are held to one standard. */
        const val WINDOW_QUALITY_MIN = MotionConfig.WINDOW_QUALITY_MIN

        /** Fewer usable windows than this cannot support a median worth calling a baseline */
        const val MIN_USABLE_WINDOWS = 12

        private const val TAG = "VRET"
    }
}

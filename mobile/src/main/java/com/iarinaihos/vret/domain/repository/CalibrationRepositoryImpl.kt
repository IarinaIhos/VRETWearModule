package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.PanTompkins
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
        val detection = PanTompkins.detect(ecgMv, samplingHz)
        val rrIntervals = detection.rrIntervalsMs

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

    companion object {
        /** Roughly 15 seconds of a resting rhythm. */
        const val MIN_INTERVALS = 15
        private const val TAG = "VRET"
    }
}

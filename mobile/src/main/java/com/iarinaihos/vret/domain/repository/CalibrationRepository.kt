package com.iarinaihos.vret.domain.repository

import com.iarinaihos.vret.domain.model.CalibrationProfile
import kotlinx.coroutines.flow.StateFlow

interface CalibrationRepository {

    val calibrationProfile: StateFlow<CalibrationProfile?>

    /** Raw ECG captured during calibration, kept so the therapist can review the waveform. */
    val calibrationWaveform: StateFlow<List<Float>>

    /** RR intervals recovered from that waveform, for the post-calibration chart. */
    val calibrationRrIntervals: StateFlow<List<Int>>

    /**
     * Runs R-peak detection over the captured ECG and stores the resulting baseline.
     *
     * @return false when the recording yields too few usable beats to describe a resting state.
     */
    suspend fun computeFromEcg(ecgMv: List<Float>, samplingHz: Int): Boolean

    fun hasValidProfile(): Boolean

    fun reset()
}

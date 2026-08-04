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

    /**
     * Derives the baseline from a resting PPG capture instead of ECG.
     *
     * Used because the Galaxy Watch ECG electrode never closes its circuit without the
     * Samsung Health Monitor setup, which makes ECG unavailable in this deployment. PPG is
     * lower rate and noisier, so the capture is correspondingly longer; everything downstream
     * consumes RR intervals and is unaffected by which sensor produced them.
     *
     * @return false when too few usable beats were recovered.
     */
    suspend fun computeFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int
    ): Boolean

    fun hasValidProfile(): Boolean

    fun reset()
}

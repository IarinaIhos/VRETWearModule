package com.iarinaihos.vret.domain.repository

import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.MotionCalibration
import kotlinx.coroutines.flow.StateFlow

interface CalibrationRepository {

    val calibrationProfile: StateFlow<CalibrationProfile?>

    /**
     * The motion side of calibration: noise floor and still level from Phase A, plus the moving
     * level and activity-matched baseline once Phase B has run. Null until a Phase A capture
     * with motion data has completed.
     */
    val motionCalibration: StateFlow<MotionCalibration?>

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

    /**
     * Phase A: the resting baseline, computed as the **median of 30-second windows** rather than
     * one block over the whole capture.
     *
     * The windowing matters twice over. It makes the baseline the same estimator the session
     * uses — SDNN especially is window-length dependent, so a 120-second block systematically
     * exceeds the 30-second figures it is later compared against. And the median makes it robust:
     * a couple of corrupted calibration windows shift a median by nothing, where they would have
     * poisoned a whole-capture figure. This is what produced RMSSD baselines of 69 and 147 from
     * the same person fifteen minutes apart.
     *
     * @param stillLevelG mean wrist motion during the capture, in g, when the accelerometer
     *   supplied any; null otherwise.
     * @param mFloorG 95th percentile of that motion — the patient's still-wrist noise floor.
     */
    suspend fun computeRestingFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        stillLevelG: Double?,
        mFloorG: Double?
    ): Boolean

    /**
     * Phase B: the activity-matched baseline, from a capture taken standing or walking calmly.
     *
     * Requires a Phase A profile to already exist — the artefact figure is defined relative to
     * it, and a moving baseline with no resting reference has nothing to extend. Validated with
     * the moving gate, not the resting one. A failure leaves Phase A entirely untouched.
     */
    suspend fun computeMovingFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        movingLevelG: Double?
    ): Boolean

    fun hasValidProfile(): Boolean

    fun reset()
}

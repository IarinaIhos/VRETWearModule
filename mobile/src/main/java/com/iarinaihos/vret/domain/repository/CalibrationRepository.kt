package com.iarinaihos.vret.domain.repository

import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.MotionCalibration
import kotlinx.coroutines.flow.StateFlow

interface CalibrationRepository {

    val calibrationProfile: StateFlow<CalibrationProfile?>

    // Noise floor and still level from Phase A, plus the moving level and activity-matched
    // baseline once Phase B has run. Null until a Phase A capture with motion data completes
    val motionCalibration: StateFlow<MotionCalibration?>

    /** RR intervals from the capture's best window, for the post-calibration chart */
    val calibrationRrIntervals: StateFlow<List<Int>>

    // Phase A: the resting baseline, computed as the median of 30-second windows rather than
    // one block over the whole capture.
    suspend fun computeRestingFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        stillLevelG: Double?,
        mFloorG: Double?
    ): Boolean

    // Phase B: the activity-matched baseline, from a capture taken standing or walking calmly.
    // Requires a Phase A profile to exist; validated with the moving gate, not the resting one;
    // a failure leaves Phase A untouched.
    suspend fun computeMovingFromPpg(
        green: List<Int>,
        greenStatus: List<Int>,
        samplingHz: Int,
        movingLevelG: Double?
    ): Boolean

    fun hasValidProfile(): Boolean

    fun reset()
}

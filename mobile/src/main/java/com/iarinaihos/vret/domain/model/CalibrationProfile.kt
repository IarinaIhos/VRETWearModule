package com.iarinaihos.vret.domain.model

/**
 * This patient's resting baseline for this session, derived from the 30 second ECG capture.
 *
 * Every session threshold is expressed relative to these numbers rather than as fixed
 * constants. Resting RMSSD varies enormously between people - a trained athlete may sit near
 * 80 ms and a sedentary patient near 25 ms - so a universal cut-off would fire constantly for
 * one and never for the other.
 */
data class CalibrationProfile(
    val baselineRmssd: Double,
    val baselineMeanRR: Double,
    val baselinePnn50: Double,
    val baselineSdnn: Double,
    val baselineHr: Int,
    /** Beats the R-peak detector found; a quality indicator for the therapist. */
    val beatCount: Int,
    /** ECG sampling rate the baseline was derived at, as reported by the watch. */
    val samplingHz: Int,
    val timestampMs: Long
)

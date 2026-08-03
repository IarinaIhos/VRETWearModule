package com.iarinaihos.vret.domain.model

import kotlinx.serialization.Serializable

/**
 * Sent once the 30 second ECG capture finishes. The waveform itself streams over the
 * `/ecg` channel; this only tells the phone how much arrived and at what rate, so its
 * R-peak detector does not have to assume a sampling frequency.
 */
@Serializable
data class CalibrationSummary(
    val startedAtMs: Long,
    val endedAtMs: Long,
    val sampleCount: Int,
    val samplingHz: Int,
    /** How many batches arrived with the finger off the crown - a data quality signal. */
    val contactLossCount: Int,
    val complete: Boolean
)

package com.iarinaihos.vret.domain.model

import com.iarinaihos.vret.domain.analysis.PpgBeatDetector

/**
 * One computed reading over a window of PPG, ready to be charted for the therapist and later
 * written to the database as-is.
 */
data class BiometricSample(
    val timestampMs: Long,
    val hr: Int,
    val rmssd: Double,
    val pnn50: Double,
    val sdnn: Double,
    val meanRr: Double,
    /** Fractional drop in RMSSD from this patient's calibrated baseline, 0..1. */
    val anxietyIndex: Float,
    val alertLevel: AlertLevel,
    /** Fraction of the window the sensor marked usable, 0..1. */
    val signalQuality: Float,
    /** Beats the detector found in the window. */
    val beatCount: Int
) {
    /**
     * Whether this reading is worth acting on. Too few beats makes RMSSD unstable regardless of
     * how clean the samples were.
     */
    val isReliable: Boolean
        get() = beatCount >= PpgBeatDetector.MIN_INTERVALS_FOR_HRV && signalQuality >= 0.6f
}

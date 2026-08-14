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
    /**
     * The therapist-facing arousal estimate: HR and HRV fused by motion confidence, then
     * smoothed across windows.
     *
     * This is what alerts are judged on and what the chart draws, so the two cannot disagree.
     * The unfused terms are kept alongside it in [anxietyFromHrv] and [anxietyFromHr] so a
     * report can show which signal was carrying the estimate at any moment.
     */
    val anxietyIndex: Float,
    /** Fractional RMSSD drop from baseline, 0..1 — the estimate before motion weighting. */
    val anxietyFromHrv: Float = 0f,
    /** Heart-rate arousal on the same scale, 0..1. */
    val anxietyFromHr: Float = 0f,
    /**
     * How much this window's estimate should be believed, 0..1.
     *
     * `max(w_hr, w_hrv)`. One means a still wrist and a fully trusted reading; near zero means
     * the estimate is being held rather than measured, and the console must say so rather than
     * presenting a held value as a fresh one.
     */
    val confidence: Float = 1f,
    /** Mean wrist motion in g above gravity, or null when no motion data covered the window. */
    val motionLevel: Double? = null,
    /** Fraction of the window above the still-wrist floor, or null when motion is unknown. */
    val activeFraction: Double? = null,
    val alertLevel: AlertLevel,
    /** Fraction of the window the sensor marked usable, 0..1. */
    val signalQuality: Float,
    /** Beats the detector found in the window. */
    val beatCount: Int
) {
    /**
     * Whether this reading is worth acting on. Too few beats makes RMSSD unstable regardless of
     * how clean the samples were.
     *
     * Deliberately unchanged by motion. This gate is about whether the *signal* was readable;
     * motion is handled by weighting instead, precisely so that a moving window still
     * contributes rather than vanishing. Folding motion in here would reintroduce the hard
     * discard the weighting exists to replace.
     */
    val isReliable: Boolean
        get() = beatCount >= PpgBeatDetector.MIN_INTERVALS_FOR_HRV && signalQuality >= 0.6f

    /** True when motion data was available for this window at all. */
    val hasMotion: Boolean get() = motionLevel != null
}

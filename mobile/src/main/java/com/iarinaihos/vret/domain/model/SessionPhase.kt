package com.iarinaihos.vret.domain.model

/**
 * Therapist-facing session phase, mirroring the watch's own state machine.
 *
 * READY exists because calibration and the session cannot overlap: calibration uses the ECG
 * tracker, which the SDK will not run alongside the continuous trackers a session needs.
 */
enum class SessionPhase {
    IDLE,
    CALIBRATING,
    READY,
    ACTIVE,
    PAUSED,
    STOPPED,
    ERROR;

    val canStartSession: Boolean get() = this == READY || this == STOPPED
    val isRunning: Boolean get() = this == ACTIVE || this == PAUSED
}

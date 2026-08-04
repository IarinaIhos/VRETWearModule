package com.iarinaihos.vret.domain.model

/**
 * IDLE -> CALIBRATING -> READY -> ACTIVE <-> PAUSED -> STOPPED
 *
 * Calibration and the session are deliberately separate phases: calibration uses
 * ECG_ON_DEMAND, which cannot run at the same time as the continuous PPG and heart
 * rate trackers the session depends on.
 */
sealed class SessionState {

    data object Idle : SessionState()

    data class Calibrating(
        val secondsRemaining: Int,
        val hasContact: Boolean
    ) : SessionState()

    /** Baseline captured; waiting for the therapist to start the exposure session. */
    data object Ready : SessionState()

    data object Active : SessionState()

    data object Paused : SessionState()

    data object Stopped : SessionState()

    data class Error(val message: String) : SessionState()

    /**
     * Whether sensors are running and the process must survive the screen turning off.
     * Drives the foreground service, without which the trackers stop delivering once the
     * watch sleeps.
     */
    val needsSensors: Boolean
        get() = this is Calibrating || this is Active

    /** Stable identifier sent to the phone, so the desktop can gate its buttons on it. */
    val wireName: String
        get() = when (this) {
            is Idle -> "IDLE"
            is Calibrating -> "CALIBRATING"
            is Ready -> "READY"
            is Active -> "ACTIVE"
            is Paused -> "PAUSED"
            is Stopped -> "STOPPED"
            is Error -> "ERROR"
        }
}

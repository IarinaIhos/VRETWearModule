package com.iarinaihos.vret.domain.model

sealed class SessionState {

    data object Idle : SessionState()

    data object Active : SessionState()

    data object Paused : SessionState()

    data object Stopped : SessionState()

    data class Error(val message: String) : SessionState()

    /** Drives the foreground service, without it the trackers stop once the screen sleeps. */
    val needsSensors: Boolean
        get() = this is Active

    // Sent to the phone, the desktop gates its controls on these names, so they must stay stable.
    val wireName: String
        get() = when (this) {
            is Idle -> "IDLE"
            is Active -> "ACTIVE"
            is Paused -> "PAUSED"
            is Stopped -> "STOPPED"
            is Error -> "ERROR"
        }
}

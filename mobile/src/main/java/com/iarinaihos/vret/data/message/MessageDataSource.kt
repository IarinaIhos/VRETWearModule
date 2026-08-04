package com.iarinaihos.vret.data.message

import kotlinx.coroutines.flow.Flow

interface MessageDataSource {

    /** Heart rate packets carrying the watch's own validated inter-beat intervals. */
    fun getHrStream(): Flow<String>

    /** The calibration summary sent once the watch finishes its ECG capture. */
    fun getCalibrationStream(): Flow<String>

    /** Watch-side session state, so the phone can reflect what the watch is actually doing. */
    fun getStateStream(): Flow<String>

    /** Sensor failures reported by the watch, surfaced to the therapist. */
    fun getSensorErrorStream(): Flow<String>

    suspend fun sendCommand(watchNodeId: String, command: String)

    suspend fun discoverWatchNodeId(): String?

    /**
     * Drops the replayed calibration summary and watch state.
     *
     * The calibration stream replays its last value so a collector that subscribes after the
     * message lands still receives it. Without clearing it, starting a second calibration
     * immediately re-delivers the *previous* summary and the run completes against an empty
     * buffer before any ECG has arrived.
     */
    fun resetReplayedState()
}

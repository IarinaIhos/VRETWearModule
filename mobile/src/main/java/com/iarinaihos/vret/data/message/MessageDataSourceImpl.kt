package com.iarinaihos.vret.data.message

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await

class MessageDataSourceImpl(private val context: Context) : MessageDataSource {

    private val _hrStream = MutableSharedFlow<String>(extraBufferCapacity = 32)
    // Replay so a listener that subscribes late still sees the summary; it arrives exactly once
    // and losing it would strand the therapist on a spinner.
    private val _calibrationStream = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)
    private val _stateStream = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 16)
    private val _sensorErrorStream = MutableSharedFlow<String>(extraBufferCapacity = 8)

    override fun getHrStream(): Flow<String> = _hrStream.asSharedFlow()
    override fun getCalibrationStream(): Flow<String> = _calibrationStream.asSharedFlow()
    override fun getStateStream(): Flow<String> = _stateStream.asSharedFlow()
    override fun getSensorErrorStream(): Flow<String> = _sensorErrorStream.asSharedFlow()

    override suspend fun sendCommand(watchNodeId: String, command: String) {
        try {
            Wearable.getMessageClient(context)
                .sendMessage(watchNodeId, PATH_COMMAND, command.toByteArray(Charsets.UTF_8))
                .await()
            Log.d(TAG, "Sent command $command")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send command $command: ${e.message}")
        }
    }

    override suspend fun discoverWatchNodeId(): String? = try {
        Wearable.getCapabilityClient(context)
            .getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .await()
            .nodes
            .firstOrNull()
            ?.id
    } catch (e: Exception) {
        Log.e(TAG, "Watch discovery failed: ${e.message}")
        null
    }

    fun emitHrMessage(json: String) {
        _hrStream.tryEmit(json)
    }

    fun emitCalibrationMessage(json: String) {
        _calibrationStream.tryEmit(json)
    }

    fun emitStateMessage(json: String) {
        _stateStream.tryEmit(json)
    }

    fun emitSensorErrorMessage(json: String) {
        _sensorErrorStream.tryEmit(json)
    }

    /** Lets a new session start from a clean slate rather than replaying the previous one. */
    fun resetReplayed() {
        _calibrationStream.resetReplayCache()
        _stateStream.resetReplayCache()
    }

    private companion object {
        const val TAG = "VRET"
        const val WATCH_CAPABILITY = "vret_watch_app"
        const val PATH_COMMAND = "/cmd"
    }
}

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

    /**
     * Names the node it sent to.
     *
     * "Sent command START" on its own is not evidence the watch heard anything: the call
     * succeeds whenever the message reaches *a* node, so a stale or wrong node id produces an
     * indistinguishable success. Recording the destination is what lets that be compared
     * against the node the watch believes it is.
     */
    override suspend fun sendCommand(watchNodeId: String, command: String) {
        try {
            Wearable.getMessageClient(context)
                .sendMessage(watchNodeId, PATH_COMMAND, command.toByteArray(Charsets.UTF_8))
                .await()
            Log.d(TAG, "Sent command $command to node $watchNodeId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send command $command to node $watchNodeId: ${e.message}")
        }
    }

    /**
     * Reports every candidate, not just the chosen one.
     *
     * `firstOrNull` over the capability's nodes is a silent coin-toss when more than one node
     * advertises it — a second watch, or a stale registration that has not yet expired. The
     * chosen node then receives commands the real watch never sees, and every log on both sides
     * looks healthy. If this ever prints more than one node, that ambiguity is the bug.
     */
    override suspend fun discoverWatchNodeId(): String? = try {
        val nodes = Wearable.getCapabilityClient(context)
            .getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .await()
            .nodes

        val chosen = nodes.firstOrNull()
        Log.i(
            TAG,
            "Watch discovery: ${nodes.size} reachable node(s) with '$WATCH_CAPABILITY' " +
                "[${nodes.joinToString { "${it.displayName}/${it.id}" }}] -> chose ${chosen?.id}"
        )
        chosen?.id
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

    override fun resetReplayedState() {
        _calibrationStream.resetReplayCache()
        _stateStream.resetReplayCache()
    }

    private companion object {
        const val TAG = "VRET"
        const val WATCH_CAPABILITY = "vret_watch_app"
        const val PATH_COMMAND = "/cmd"
    }
}

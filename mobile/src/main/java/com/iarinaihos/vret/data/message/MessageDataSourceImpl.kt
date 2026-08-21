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
    private val _stateStream = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 16)
    private val _sensorErrorStream = MutableSharedFlow<String>(extraBufferCapacity = 8)

    override fun getHrStream(): Flow<String> = _hrStream.asSharedFlow()
    override fun getStateStream(): Flow<String> = _stateStream.asSharedFlow()
    override fun getSensorErrorStream(): Flow<String> = _sensorErrorStream.asSharedFlow()

    /**sendMessage reports success even when the node id is stale, so the destination is logged
     * to allow checking it against the node the watch actually has*/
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

    /** more than one node can advertise the capability (a second watch, or a stale registration),
     * so all candidates are logged before the first one is picked*/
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

    fun emitStateMessage(json: String) {
        _stateStream.tryEmit(json)
    }

    fun emitSensorErrorMessage(json: String) {
        _sensorErrorStream.tryEmit(json)
    }

    override fun resetReplayedState() {
        _stateStream.resetReplayCache()
    }

    private companion object {
        const val TAG = "VRET"
        const val WATCH_CAPABILITY = "vret_watch_app"
        const val PATH_COMMAND = "/cmd"
    }
}

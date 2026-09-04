package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.data.channel.ChannelDataSource
import com.iarinaihos.vret.data.sensor.SensorDataSource
import com.iarinaihos.vret.data.sensor.SensorException
import com.iarinaihos.vret.domain.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SessionRepositoryImpl(
    private val sensorDataSource: SensorDataSource,
    private val channelDataSource: ChannelDataSource,
    private val serviceController: ForegroundServiceController,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : SessionRepository {

    private val _sessionState = MutableStateFlow<SessionState>(SessionState.Idle)
    override val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val transitionLock = Mutex()
    private var phoneNodeId: String? = null
    private val streamJobs = mutableListOf<Job>()

    init {
        scope.launch {
            sensorDataSource.errors.collect { error ->
                Log.e(TAG, "Sensor error: ${error.code} - ${error.message}")
                phoneNodeId?.let { node ->
                    channelDataSource.sendSensorError(node, error.code, error.message)
                }
            }
        }
    }

    override suspend fun startSession() {
        transitionLock.withLock {
            if (_sessionState.value == SessionState.Active) return
            try {
                val nodeId = resolvePhoneNode()
                sensorDataSource.connect()
                serviceController.start()
                channelDataSource.openPpgChannel(nodeId)
                launchStreams(nodeId)
                sensorDataSource.startPpg()
                sensorDataSource.startHr()
                setState(SessionState.Active)
                startMotionQuietly(nodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failWith("Could not start the session", e)
            }
        }
    }

    override suspend fun pauseSession() {
        transitionLock.withLock {
            stopStreaming()
            setState(SessionState.Paused)
        }
    }

    override suspend fun resumeSession() {
        transitionLock.withLock {
            try {
                val nodeId = resolvePhoneNode()
                sensorDataSource.connect()
                serviceController.start()
                channelDataSource.openPpgChannel(nodeId)
                launchStreams(nodeId)
                sensorDataSource.startPpg()
                sensorDataSource.startHr()
                setState(SessionState.Active)
                startMotionQuietly(nodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failWith("Could not resume the session", e)
            }
        }
    }

    override suspend fun stopSession() {
        transitionLock.withLock {
            stopStreaming()
            sensorDataSource.disconnect()
            setState(SessionState.Stopped)
            phoneNodeId = null
        }
    }

    // Motion only qualifies the PPG, so its failure must never prevent or end a session
    private suspend fun startMotionQuietly(nodeId: String) {
        runCatching {
            channelDataSource.openAccelChannel(nodeId)
            sensorDataSource.startAccel()
        }.onFailure {
            Log.w(TAG, "Motion capture unavailable, continuing without it: ${it.message}")
        }
    }

    private fun launchStreams(nodeId: String) {
        streamJobs += scope.launch {
            sensorDataSource.getPpgFlow().collect { channelDataSource.sendPpgPacket(it) }
        }
        streamJobs += scope.launch {
            sensorDataSource.getAccelFlow().collect { channelDataSource.sendAccelPacket(it) }
        }
        streamJobs += scope.launch {
            sensorDataSource.getHrFlow().collect { channelDataSource.sendHrPacket(nodeId, it) }
        }
        /**The HR tracker batches inter-beat intervals while the watch dozes, therefore periodic
         * flushes keep them arriving steadily instead of in bursts of a minute or more*/
        streamJobs += scope.launch {
            while (true) {
                delay(FLUSH_INTERVAL_MS)
                sensorDataSource.flush()
            }
        }
    }

    private suspend fun stopStreaming() {
        streamJobs.forEach { it.cancelAndJoin() }
        streamJobs.clear()
        sensorDataSource.stopAll()
        channelDataSource.closePpgChannel()
        channelDataSource.closeAccelChannel()
        serviceController.stop()
    }

    private suspend fun failWith(context: String, cause: Exception) {
        val detail = (cause as? SensorException)?.error?.message
            ?: cause.message
            ?: "Unknown error"
        Log.e(TAG, "$context: $detail", cause)
        runCatching { stopStreaming() }
        setState(SessionState.Error("$context: $detail"))
    }

    private suspend fun resolvePhoneNode(): String {
        val nodeId = phoneNodeId
            ?: channelDataSource.discoverPhoneNodeId()
            ?: error("Phone not reachable. Check that it is paired and nearby.")
        phoneNodeId = nodeId
        return nodeId
    }

    private fun setState(state: SessionState) {
        _sessionState.value = state
        val nodeId = phoneNodeId ?: return
        scope.launch {
            runCatching { channelDataSource.sendSessionState(nodeId, state.wireName) }
        }
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        /** One second, matching the phone's analysis cadence: with the foreground service's
         * wake lock keeping this timer on schedule, each flush delivers one packet and the
         * phone produces one reading per flush, so the flush interval IS the display cadence*/
        const val FLUSH_INTERVAL_MS = 1_000L
    }
}

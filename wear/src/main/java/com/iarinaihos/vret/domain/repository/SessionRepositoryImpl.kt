package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.data.channel.ChannelDataSource
import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.SensorDataSource
import com.iarinaihos.vret.data.sensor.SensorException
import com.iarinaihos.vret.domain.model.CalibrationSummary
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
    private var calibrationJob: Job? = null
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

    override suspend fun beginCalibration() {
        transitionLock.withLock {
            if (_sessionState.value is SessionState.Calibrating) return
            calibrationJob?.cancel()
            calibrationJob = scope.launch { runCalibration() }
        }
    }

    /**
     * Captures a fixed 30 second ECG window. The previous implementation ended calibration
     * on the first packet, so a baseline was never actually accumulated.
     */
    private suspend fun runCalibration() {
        val startedAt = System.currentTimeMillis()
        var sampleCount = 0
        var contactLosses = 0
        try {
            val nodeId = resolvePhoneNode()
            // ECG_ON_DEMAND is invalid while a continuous tracker runs, so tear the
            // session streams down first.
            stopStreaming()
            sensorDataSource.connect()
            channelDataSource.openEcgChannel(nodeId)
            setState(SessionState.Calibrating(CALIBRATION_SECONDS, hasContact = false))

            // Subscribed before the tracker starts, otherwise the first batches are
            // dropped by the buffered SharedFlow.
            val collector = scope.launch {
                sensorDataSource.getEcgFlow().collect { packet ->
                    sampleCount += packet.ecgMv.size
                    if (!packet.hasContact) contactLosses++
                    channelDataSource.sendEcgPacket(packet)
                    val current = _sessionState.value
                    if (current is SessionState.Calibrating &&
                        current.hasContact != packet.hasContact
                    ) {
                        setState(current.copy(hasContact = packet.hasContact))
                    }
                }
            }

            sensorDataSource.startEcg()
            for (remaining in CALIBRATION_SECONDS - 1 downTo 0) {
                delay(1_000)
                // Keeps samples arriving steadily rather than in bursts once the screen sleeps.
                sensorDataSource.flush()
                val current = _sessionState.value as? SessionState.Calibrating ?: break
                setState(current.copy(secondsRemaining = remaining))
            }

            collector.cancelAndJoin()
            sensorDataSource.stopAll()
            channelDataSource.closeEcgChannel()

            val summary = CalibrationSummary(
                startedAtMs = startedAt,
                endedAtMs = System.currentTimeMillis(),
                sampleCount = sampleCount,
                samplingHz = EcgPacket.ECG_SAMPLING_HZ,
                contactLossCount = contactLosses,
                complete = sampleCount >= MIN_ECG_SAMPLES
            )
            channelDataSource.sendCalibrationSummary(nodeId, summary)

            setState(
                if (summary.complete) {
                    SessionState.Ready
                } else {
                    SessionState.Error("Not enough ECG captured. Keep a finger on the crown.")
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failWith("Calibration failed", e)
        }
    }

    /**
     * Narrated step by step, because every call it makes can fail by doing nothing.
     *
     * The connect, the channel open and the tracker start each return early and silently when
     * they believe the work is already done, and each awaits a Wearable API with no timeout.
     * With no logging between them, a start that silently stopped partway was indistinguishable
     * from one that never ran - the watch simply kept displaying whatever state it was already
     * in while the phone collected nothing for two minutes and reported an empty capture.
     *
     * These lines are what turn that into a locatable fault. They are cheap: five entries per
     * session start, none of them in a loop.
     */
    override suspend fun startSession() {
        transitionLock.withLock {
            if (_sessionState.value == SessionState.Active) {
                Log.i(TAG, "startSession ignored - already active")
                return
            }
            try {
                Log.i(TAG, "startSession: resolving phone node")
                val nodeId = resolvePhoneNode()
                // Calibration's ECG tracker must be gone before continuous ones start.
                calibrationJob?.cancelAndJoin()
                sensorDataSource.stopAll()
                channelDataSource.closeEcgChannel()

                Log.i(TAG, "startSession: connecting to the health service")
                sensorDataSource.connect()
                serviceController.start()

                Log.i(TAG, "startSession: opening the PPG channel to $nodeId")
                channelDataSource.openPpgChannel(nodeId)
                launchStreams(nodeId)

                Log.i(TAG, "startSession: starting the PPG and HR trackers")
                sensorDataSource.startPpg()
                sensorDataSource.startHr()
                setState(SessionState.Active)
                Log.i(TAG, "startSession: active and streaming")

                /*
                 * Motion is set up last, after the session is already live and reported.
                 *
                 * It qualifies the PPG rather than replacing it, so nothing about it is worth
                 * delaying the clinical signal for. Opening its channel before the trackers
                 * started meant a phone that was slow to answer held up PPG itself — the
                 * session recorded nothing at all rather than recording without motion.
                 */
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
            calibrationJob?.cancel()
            calibrationJob = null
            stopStreaming()
            channelDataSource.closeEcgChannel()
            sensorDataSource.disconnect()
            setState(SessionState.Stopped)
            phoneNodeId = null
        }
    }

    /**
     * Best effort, and never allowed to fail a session.
     *
     * A session without motion is the system as it was before motion existed: every window
     * fully trusted. A session that failed to start because motion could not be set up is a
     * strictly worse outcome than that, so nothing here is permitted to propagate.
     */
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
        // The heart rate tracker otherwise withholds inter-beat intervals while the watch
        // dozes and releases them in bursts of a minute or more. Nothing is lost, but a
        // therapist reacting to a patient's state cannot wait a minute to see it.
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

    private suspend fun failWith(context: String, cause: Exception): Unit {
        val detail = (cause as? SensorException)?.error?.message
            ?: cause.message
            ?: "Unknown error"
        Log.e(TAG, "$context: $detail", cause)
        runCatching { stopStreaming() }
        runCatching { channelDataSource.closeEcgChannel() }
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
        const val CALIBRATION_SECONDS = 30

        /** Short enough that the therapist sees changes promptly, long enough not to churn. */
        const val FLUSH_INTERVAL_MS = 2_000L
        /** Roughly two seconds of 500 Hz ECG - below this there is nothing to baseline. */
        const val MIN_ECG_SAMPLES = 1_000
    }
}

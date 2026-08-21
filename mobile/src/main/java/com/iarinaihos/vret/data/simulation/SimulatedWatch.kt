package com.iarinaihos.vret.data.simulation

import android.util.Log
import com.iarinaihos.vret.data.channel.MobileChannelDataSourceImpl
import com.iarinaihos.vret.data.message.MessageDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.random.Random

/** Stands in for a paired watch so the phone can run on a single emulator (emulator-to-emulator
 * Data Layer pairing is not possible). Only the transport is replaced: synthetic packets go
 * through the real channel and message flows, so parsing, beat detection, windowing and
 * alerting all run as with a real watch. Selected by the simulatedWatch build flag*/
class SimulatedWatch(
    private val channelDataSource: MobileChannelDataSourceImpl,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : MessageDataSource {

    private val _hrStream = MutableSharedFlow<String>(extraBufferCapacity = 32)
    private val _stateStream = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 16)
    private val _sensorErrorStream = MutableSharedFlow<String>(extraBufferCapacity = 8)

    override fun getHrStream(): Flow<String> = _hrStream.asSharedFlow()
    override fun getStateStream(): Flow<String> = _stateStream.asSharedFlow()
    override fun getSensorErrorStream(): Flow<String> = _sensorErrorStream.asSharedFlow()

    private var sessionJob: Job? = null

    override suspend fun discoverWatchNodeId(): String = SIMULATED_NODE

    override fun resetReplayedState() {
        _stateStream.resetReplayCache()
    }

    override suspend fun sendCommand(watchNodeId: String, command: String) {
        Log.i(TAG, "SIMULATED WATCH received $command")
        when (command) {
            "START", "RESUME" -> startSession()
            "PAUSE", "STOP" -> stopSession()
            else -> Log.w(TAG, "SIMULATED WATCH ignoring $command")
        }
    }

    /** Streams PPG and heart rate, ramping toward a stressed rhythm partway through; without
     * the ramp the synthetic patient would stay on its baseline and no alert would ever fire*/
    private fun startSession() {
        sessionJob?.cancel()
        sessionJob = scope.launch {
            emitState("ACTIVE")
            val startedAt = System.currentTimeMillis()
            val random = Random(SESSION_SEED)
            var carryover = mutableListOf<Int>()

            while (true) {
                val elapsed = System.currentTimeMillis() - startedAt
                val stress = stressFactor(elapsed)
                val meanRr = (RESTING_RR_MS - (RESTING_RR_MS - STRESSED_RR_MS) * stress)
                    .roundToInt()
                val variability = (RESTING_VARIABILITY_MS -
                    (RESTING_VARIABILITY_MS - STRESSED_VARIABILITY_MS) * stress).roundToInt()

                val beats = List(BEATS_PER_CHUNK) {
                    meanRr + random.nextInt(-variability, variability + 1)
                }
                carryover = beats.toMutableList()

                val pulse = SyntheticSignals.ppgWaveform(beats, SyntheticSignals.PPG_HZ)
                val perBatch = SyntheticSignals.PPG_HZ / BATCHES_PER_SECOND
                var offset = 0
                while (offset < pulse.size) {
                    val slice = pulse.subList(offset, minOf(offset + perBatch, pulse.size))
                    val now = System.currentTimeMillis()
                    channelDataSource.emitPpgLine(
                        """{"timestampMs":$now,"endTimestampMs":${now + BATCH_MS},""" +
                            """"green":${slice.joinToString(",", "[", "]")},""" +
                            """"ir":[],"red":[],""" +
                            """"greenStatus":${slice.joinToString(",", "[", "]") { "0" }}}"""
                    )
                    offset += perBatch
                    delay(BATCH_MS)
                }

                // the watch's own heart rate, kept as an independent cross-check
                val bpm = (60_000.0 / carryover.average()).roundToInt()
                _hrStream.emit(
                    """{"timestampMs":${System.currentTimeMillis()},"hr":$bpm,""" +
                        """"hrStatus":1,"ibiList":${carryover.take(2).joinToString(",", "[", "]")}}"""
                )
            }
        }
    }

    /** Zero while resting, ramping to one as the simulated exposure takes effect*/
    private fun stressFactor(elapsedMs: Long): Double = when {
        elapsedMs < RAMP_START_MS -> 0.0
        elapsedMs > RAMP_END_MS -> 1.0
        else -> (elapsedMs - RAMP_START_MS).toDouble() / (RAMP_END_MS - RAMP_START_MS)
    }

    private fun stopSession() {
        sessionJob?.cancel()
        sessionJob = null
        scope.launch { emitState("PAUSED") }
    }

    private suspend fun emitState(state: String) {
        _stateStream.emit("""{"state":"$state"}""")
    }

    private companion object {
        const val TAG = "VRET"
        const val SIMULATED_NODE = "simulated-watch"

        const val BATCHES_PER_SECOND = 5
        const val BATCH_MS = 1_000L / BATCHES_PER_SECOND

        const val RESTING_RR_MS = 800
        const val RESTING_VARIABILITY_MS = 30

        /** About 97 bpm, past the +30% heart rate threshold for a 75 bpm baseline*/
        const val STRESSED_RR_MS = 620

        /** Near-flat variability, far below the 50% RMSSD drop threshold*/
        const val STRESSED_VARIABILITY_MS = 4

        const val RAMP_START_MS = 45_000L
        const val RAMP_END_MS = 90_000L

        const val BEATS_PER_CHUNK = 2
        const val SESSION_SEED = 99L
    }
}

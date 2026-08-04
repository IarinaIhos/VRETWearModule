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

/**
 * Stands in for a paired watch so the phone can be exercised on a single emulator.
 *
 * Emulator-to-emulator Data Layer pairing is not possible: Play Services only exposes
 * `Wearable.API` via the companion app, and the current companion app pairs over Bluetooth
 * only. This replaces just that transport hop - synthetic packets are pushed through the real
 * channel and message flows, so the listener parsing, R-peak detection, sliding window,
 * baseline derivation and alert evaluation all run exactly as they would with a real watch.
 *
 * Selected only when the build was assembled with `-PsimulatedWatch=true`.
 */
class SimulatedWatch(
    private val channelDataSource: MobileChannelDataSourceImpl,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : MessageDataSource {

    private val _hrStream = MutableSharedFlow<String>(extraBufferCapacity = 32)
    private val _calibrationStream = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)
    private val _stateStream = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 16)
    private val _sensorErrorStream = MutableSharedFlow<String>(extraBufferCapacity = 8)

    override fun getHrStream(): Flow<String> = _hrStream.asSharedFlow()
    override fun getCalibrationStream(): Flow<String> = _calibrationStream.asSharedFlow()
    override fun getStateStream(): Flow<String> = _stateStream.asSharedFlow()
    override fun getSensorErrorStream(): Flow<String> = _sensorErrorStream.asSharedFlow()

    private var calibrationJob: Job? = null
    private var sessionJob: Job? = null

    override suspend fun discoverWatchNodeId(): String = SIMULATED_NODE

    override fun resetReplayedState() {
        _calibrationStream.resetReplayCache()
        _stateStream.resetReplayCache()
    }

    override suspend fun sendCommand(watchNodeId: String, command: String) {
        Log.i(TAG, "SIMULATED WATCH received $command")
        when (command) {
            "CALIBRATE" -> startCalibration()
            "START" -> startSession()
            "PAUSE", "STOP" -> stopSession()
            "RESUME" -> startSession()
            else -> Log.w(TAG, "SIMULATED WATCH ignoring $command")
        }
    }

    // ---------------- calibration ----------------

    private fun startCalibration() {
        calibrationJob?.cancel()
        sessionJob?.cancel()
        calibrationJob = scope.launch {
            emitState("CALIBRATING")

            // A resting rhythm, matching what the real watch captures over 30 seconds of ECG.
            val rr = SyntheticSignals.rrSeries(
                meanRrMs = RESTING_RR_MS,
                beats = CALIBRATION_BEATS,
                variabilityMs = RESTING_VARIABILITY_MS
            )
            val waveform = SyntheticSignals.ecgWaveform(rr, SyntheticSignals.ECG_HZ)

            val batch = SyntheticSignals.ECG_HZ / BATCHES_PER_SECOND
            var sent = 0
            var offset = 0
            while (offset < waveform.size) {
                val slice = waveform.subList(offset, minOf(offset + batch, waveform.size))
                val now = System.currentTimeMillis()
                channelDataSource.emitEcgLine(
                    """{"timestampMs":$now,"endTimestampMs":${now + BATCH_MS},""" +
                        """"ecgMv":${slice.joinToString(",", "[", "]")},""" +
                        """"sequence":[],"leadOff":0}"""
                )
                sent += slice.size
                offset += batch
                delay(BATCH_MS)
            }

            val finished = System.currentTimeMillis()
            _calibrationStream.emit(
                """{"startedAtMs":${finished - CALIBRATION_MS},"endedAtMs":$finished,""" +
                    """"sampleCount":$sent,"samplingHz":${SyntheticSignals.ECG_HZ},""" +
                    """"contactLossCount":0,"complete":true}"""
            )
            emitState("READY")
            Log.i(TAG, "SIMULATED WATCH finished calibration with $sent ECG samples")
        }
    }

    // ---------------- session ----------------

    /**
     * Streams PPG and heart rate, and deliberately ramps toward a stressed rhythm partway
     * through: the rate climbs and beat-to-beat variability collapses. Without that the
     * synthetic patient would sit exactly on their own baseline forever and no threshold
     * would ever be crossed, so the alerting path would go untested.
     */
    private fun startSession() {
        sessionJob?.cancel()
        calibrationJob?.cancel()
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

                // Enough beats to synthesise one second of pulse, plus a little overlap.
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

                // The watch's own validated heart rate, as an independent cross-check.
                val bpm = (60_000.0 / carryover.average()).roundToInt()
                _hrStream.emit(
                    """{"timestampMs":${System.currentTimeMillis()},"hr":$bpm,""" +
                        """"hrStatus":1,"ibiList":${carryover.take(2).joinToString(",", "[", "]")}}"""
                )
            }
        }
    }

    /** Zero while resting, ramping to one as the simulated exposure takes effect. */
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

        const val CALIBRATION_BEATS = 37
        const val CALIBRATION_MS = 30_000L

        const val RESTING_RR_MS = 800
        const val RESTING_VARIABILITY_MS = 30

        /** About 97 bpm, past the +30% heart rate threshold for an 75 bpm baseline. */
        const val STRESSED_RR_MS = 620

        /** Near-flat variability, which collapses RMSSD far below the 50% floor. */
        const val STRESSED_VARIABILITY_MS = 4

        const val RAMP_START_MS = 45_000L
        const val RAMP_END_MS = 90_000L

        const val BEATS_PER_CHUNK = 2
        const val SESSION_SEED = 99L
    }
}

package com.iarinaihos.vret.data.sensor

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Replays [SyntheticSignals] in real time so the full watch -> phone pipeline can be
 * exercised on an emulator, where the Samsung Health Tracking Service does not exist.
 *
 * Selected at runtime by [com.iarinaihos.vret.WearAppContainer] when the build was assembled
 * with `-PfakeSensors=true`. Deliberately honours the same ECG/continuous mutual exclusion as
 * the real implementation, so the state machine is tested under the same constraint.
 */
class FakeSensorDataSource(
    private val rrIntervalsMs: List<Int> = SyntheticSignals.rrSeries(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : SensorDataSource {

    private val _ppgFlow = MutableSharedFlow<PpgPacket>(extraBufferCapacity = 256)
    private val _hrFlow = MutableSharedFlow<HrPacket>(extraBufferCapacity = 32)
    private val _ecgFlow = MutableSharedFlow<EcgPacket>(extraBufferCapacity = 256)
    private val _accelFlow = MutableSharedFlow<AccelPacket>(extraBufferCapacity = 256)
    private val _errors = MutableSharedFlow<SensorError>(extraBufferCapacity = 8)

    override val errors: Flow<SensorError> = _errors.asSharedFlow()
    override fun getPpgFlow(): Flow<PpgPacket> = _ppgFlow.asSharedFlow()
    override fun getHrFlow(): Flow<HrPacket> = _hrFlow.asSharedFlow()
    override fun getEcgFlow(): Flow<EcgPacket> = _ecgFlow.asSharedFlow()
    override fun getAccelFlow(): Flow<AccelPacket> = _accelFlow.asSharedFlow()

    private var connected = false
    private var ecgJob: Job? = null
    private var ppgJob: Job? = null
    private var hrJob: Job? = null
    private var accelJob: Job? = null

    override suspend fun connect() {
        delay(300)
        connected = true
        Log.i(TAG, "Fake sensors connected - synthetic signals only")
    }

    override fun isConnected(): Boolean = connected

    override fun supportsEcg(): Boolean = true

    override suspend fun startEcg() {
        if (ecgJob != null) return
        if (ppgJob != null || hrJob != null) {
            throw SensorException(SensorError.ConcurrentTracker)
        }
        val waveform = SyntheticSignals.ecgWaveform(rrIntervalsMs)
        val samplesPerBatch = EcgPacket.ECG_SAMPLING_HZ / BATCHES_PER_SECOND
        ecgJob = scope.launch {
            var offset = 0
            while (true) {
                // Loop the waveform so a 30 second capture always has data to send.
                if (offset >= waveform.size) offset = 0
                val batch = waveform.subList(
                    offset,
                    minOf(offset + samplesPerBatch, waveform.size)
                ).toList()
                val now = System.currentTimeMillis()
                _ecgFlow.tryEmit(
                    EcgPacket(
                        timestampMs = now,
                        endTimestampMs = now + (1000 / BATCHES_PER_SECOND),
                        ecgMv = batch,
                        sequence = List(batch.size) { offset + it },
                        leadOff = EcgPacket.LEAD_OFF_ATTACHED
                    )
                )
                offset += samplesPerBatch
                delay(1000L / BATCHES_PER_SECOND)
            }
        }
    }

    override suspend fun startPpg() {
        if (ppgJob != null) return
        if (ecgJob != null) throw SensorException(SensorError.ConcurrentTracker)
        val waveform = SyntheticSignals.ppgWaveform(rrIntervalsMs)
        val samplesPerBatch = SyntheticSignals.PPG_SAMPLING_HZ / BATCHES_PER_SECOND
        ppgJob = scope.launch {
            var offset = 0
            while (true) {
                if (offset >= waveform.size) offset = 0
                val batch = waveform.subList(
                    offset,
                    minOf(offset + samplesPerBatch, waveform.size)
                ).toList()
                val now = System.currentTimeMillis()
                _ppgFlow.tryEmit(
                    PpgPacket(
                        timestampMs = now,
                        endTimestampMs = now + (1000 / BATCHES_PER_SECOND),
                        green = batch,
                        ir = batch.map { it / 2 },
                        red = batch.map { it / 3 },
                        greenStatus = List(batch.size) { PPG_STATUS_OK }
                    )
                )
                offset += samplesPerBatch
                delay(1000L / BATCHES_PER_SECOND)
            }
        }
    }

    override suspend fun startHr() {
        if (hrJob != null) return
        if (ecgJob != null) throw SensorException(SensorError.ConcurrentTracker)
        hrJob = scope.launch {
            var beat = 0
            while (true) {
                val window = List(HR_IBI_PER_PACKET) {
                    rrIntervalsMs[(beat + it) % rrIntervalsMs.size]
                }
                beat += HR_IBI_PER_PACKET
                _hrFlow.tryEmit(
                    HrPacket(
                        timestampMs = System.currentTimeMillis(),
                        hr = (60_000.0 / window.average()).toInt(),
                        hrStatus = HrPacket.HR_STATUS_VALID,
                        ibiList = window
                    )
                )
                delay(1_000)
            }
        }
    }

    /**
     * A still wrist: gravity plus a little sensor noise.
     *
     * Deliberately quiet rather than varied, so the simulated pipeline behaves like the one
     * that existed before motion weighting - every window fully trusted. A synthetic signal
     * that wandered would make emulator runs disagree with device runs for reasons that have
     * nothing to do with the code under test.
     */
    override suspend fun startAccel() {
        if (accelJob != null) return
        val samplesPerBatch = (ACCEL_HZ / BATCHES_PER_SECOND).coerceAtLeast(1)
        accelJob = scope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                _accelFlow.tryEmit(
                    AccelPacket(
                        timestampMs = now,
                        endTimestampMs = now + (1000 / BATCHES_PER_SECOND),
                        // Gravity resolved onto one axis, as a watch lying flat would read.
                        x = List(samplesPerBatch) { noise() },
                        y = List(samplesPerBatch) { noise() },
                        z = List(samplesPerBatch) { STILL_GRAVITY_COUNTS + noise() }
                    )
                )
                delay(1000L / BATCHES_PER_SECOND)
            }
        }
    }

    private fun noise(): Int = (-ACCEL_NOISE_COUNTS..ACCEL_NOISE_COUNTS).random()

    /** Synthetic signals are emitted as they are generated, so there is nothing to flush. */
    override suspend fun flush() = Unit

    override suspend fun stopAll() {
        ecgJob?.cancel()
        ppgJob?.cancel()
        hrJob?.cancel()
        accelJob?.cancel()
        ecgJob = null
        ppgJob = null
        hrJob = null
        accelJob = null
    }

    override fun disconnect() {
        connected = false
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val BATCHES_PER_SECOND = 5
        const val HR_IBI_PER_PACKET = 2
        const val PPG_STATUS_OK = 0
        const val ACCEL_HZ = 25

        /**
         * Matches `MotionConfig.GRAVITY_COUNTS`, measured on the real watch. Keeping the two in
         * step is what stops an emulator run disagreeing with a device run about how much a
         * still wrist is moving.
         */
        const val STILL_GRAVITY_COUNTS = 4_141

        /** Comparable to the sd of 15-27 counts observed on a still device. */
        const val ACCEL_NOISE_COUNTS = 20
    }
}

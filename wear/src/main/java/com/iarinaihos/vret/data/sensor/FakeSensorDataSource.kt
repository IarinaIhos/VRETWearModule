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
    private val _errors = MutableSharedFlow<SensorError>(extraBufferCapacity = 8)

    override val errors: Flow<SensorError> = _errors.asSharedFlow()
    override fun getPpgFlow(): Flow<PpgPacket> = _ppgFlow.asSharedFlow()
    override fun getHrFlow(): Flow<HrPacket> = _hrFlow.asSharedFlow()
    override fun getEcgFlow(): Flow<EcgPacket> = _ecgFlow.asSharedFlow()

    private var connected = false
    private var ecgJob: Job? = null
    private var ppgJob: Job? = null
    private var hrJob: Job? = null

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

    /** Synthetic signals are emitted as they are generated, so there is nothing to flush. */
    override suspend fun flush() = Unit

    override suspend fun stopAll() {
        ecgJob?.cancel()
        ppgJob?.cancel()
        hrJob?.cancel()
        ecgJob = null
        ppgJob = null
        hrJob = null
    }

    override fun disconnect() {
        connected = false
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val BATCHES_PER_SECOND = 5
        const val HR_IBI_PER_PACKET = 2
        const val PPG_STATUS_OK = 0
    }
}

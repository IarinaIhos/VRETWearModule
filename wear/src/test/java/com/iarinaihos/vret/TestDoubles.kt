package com.iarinaihos.vret

import com.iarinaihos.vret.data.channel.ChannelDataSource
import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import com.iarinaihos.vret.data.sensor.SensorDataSource
import com.iarinaihos.vret.data.sensor.SensorError
import com.iarinaihos.vret.domain.repository.ForegroundServiceController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Test doubles that record calls and let tests emit sensor data on demand */
class RecordingSensorDataSource : SensorDataSource {

    val calls = mutableListOf<String>()

    private val _ppgFlow = MutableSharedFlow<PpgPacket>(extraBufferCapacity = 64)
    private val _hrFlow = MutableSharedFlow<HrPacket>(extraBufferCapacity = 64)
    private val _accelFlow = MutableSharedFlow<AccelPacket>(extraBufferCapacity = 64)
    private val _errors = MutableSharedFlow<SensorError>(extraBufferCapacity = 8)

    override val errors: Flow<SensorError> = _errors.asSharedFlow()
    override fun getPpgFlow(): Flow<PpgPacket> = _ppgFlow.asSharedFlow()
    override fun getHrFlow(): Flow<HrPacket> = _hrFlow.asSharedFlow()
    override fun getAccelFlow(): Flow<AccelPacket> = _accelFlow.asSharedFlow()

    var connectFailure: Exception? = null

    override suspend fun connect() {
        calls += "connect"
        connectFailure?.let { throw it }
    }

    var accelFailure: Exception? = null

    override suspend fun startPpg() { calls += "startPpg" }
    override suspend fun startHr() { calls += "startHr" }
    override suspend fun startAccel() {
        calls += "startAccel"
        accelFailure?.let { throw it }
    }
    override suspend fun flush() { calls += "flush" }
    override suspend fun stopAll() { calls += "stopAll" }
    override fun disconnect() { calls += "disconnect" }

    suspend fun emitAccel(packet: AccelPacket) = _accelFlow.emit(packet)
    suspend fun emitPpg(packet: PpgPacket) = _ppgFlow.emit(packet)
    suspend fun emitHr(packet: HrPacket) = _hrFlow.emit(packet)
    suspend fun emitError(error: SensorError) = _errors.emit(error)
}

class RecordingChannelDataSource(
    private var phoneNode: String? = "phone-node"
) : ChannelDataSource {

    val calls = mutableListOf<String>()
    val ppgPackets = mutableListOf<PpgPacket>()
    val accelPackets = mutableListOf<AccelPacket>()
    val hrPackets = mutableListOf<HrPacket>()
    val states = mutableListOf<String>()
    val errors = mutableListOf<Pair<String, String>>()

    fun setPhoneUnreachable() { phoneNode = null }

    override suspend fun discoverPhoneNodeId(): String? = phoneNode

    override suspend fun openPpgChannel(phoneNodeId: String) { calls += "openPpg" }
    override suspend fun sendPpgPacket(packet: PpgPacket) { ppgPackets += packet }
    override suspend fun closePpgChannel() { calls += "closePpg" }

    override suspend fun openAccelChannel(phoneNodeId: String) { calls += "openAccel" }
    override suspend fun sendAccelPacket(packet: AccelPacket) { accelPackets += packet }
    override suspend fun closeAccelChannel() { calls += "closeAccel" }

    override suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket) { hrPackets += packet }

    override suspend fun sendSessionState(phoneNodeId: String, state: String) { states += state }

    override suspend fun sendSensorError(phoneNodeId: String, code: String, message: String) {
        errors += code to message
    }
}

class RecordingServiceController : ForegroundServiceController {
    var running = false
        private set
    var startCount = 0
        private set

    override fun start() {
        running = true
        startCount++
    }

    override fun stop() {
        running = false
    }
}

package com.iarinaihos.vret.data.channel

import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket

interface ChannelDataSource {

    suspend fun discoverPhoneNodeId(): String?

    suspend fun openPpgChannel(phoneNodeId: String)
    suspend fun sendPpgPacket(packet: PpgPacket)
    suspend fun closePpgChannel()

    /** Accel streams over a channel, like PPG, so both reach the phone with similar latency. The
     * phone analyses each PPG window together with the motion measured over the same time span*/
    suspend fun openAccelChannel(phoneNodeId: String)
    suspend fun sendAccelPacket(packet: AccelPacket)
    suspend fun closeAccelChannel()

    suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket)

    suspend fun sendSessionState(phoneNodeId: String, state: String)

    suspend fun sendSensorError(phoneNodeId: String, code: String, message: String)
}

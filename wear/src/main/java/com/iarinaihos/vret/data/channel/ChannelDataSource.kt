package com.iarinaihos.vret.data.channel

import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import com.iarinaihos.vret.domain.model.CalibrationSummary

interface ChannelDataSource {

    suspend fun discoverPhoneNodeId(): String?

    suspend fun openPpgChannel(phoneNodeId: String)
    suspend fun sendPpgPacket(packet: PpgPacket)
    suspend fun closePpgChannel()

    /**
     * ECG uses a channel rather than a message because 30 seconds at 500 Hz is roughly
     * 15,000 samples - well past the 100 KB MessageClient payload ceiling. Streaming it
     * also lets the therapist watch the waveform build up live during calibration.
     */
    suspend fun openEcgChannel(phoneNodeId: String)
    suspend fun sendEcgPacket(packet: EcgPacket)
    suspend fun closeEcgChannel()

    /**
     * A channel rather than messages, for the same reason PPG uses one: motion is sampled at a
     * comparable rate for the whole session, and it has to arrive on the same cadence as the
     * PPG it describes. Sending it by a different mechanism would introduce a delivery skew
     * between two streams whose alignment is the entire point.
     */
    suspend fun openAccelChannel(phoneNodeId: String)
    suspend fun sendAccelPacket(packet: AccelPacket)
    suspend fun closeAccelChannel()

    suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket)

    suspend fun sendCalibrationSummary(phoneNodeId: String, summary: CalibrationSummary)

    suspend fun sendSessionState(phoneNodeId: String, state: String)

    suspend fun sendSensorError(phoneNodeId: String, code: String, message: String)
}

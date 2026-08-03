package com.iarinaihos.vret.data.channel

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

    suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket)

    suspend fun sendCalibrationSummary(phoneNodeId: String, summary: CalibrationSummary)

    suspend fun sendSessionState(phoneNodeId: String, state: String)

    suspend fun sendSensorError(phoneNodeId: String, code: String, message: String)
}

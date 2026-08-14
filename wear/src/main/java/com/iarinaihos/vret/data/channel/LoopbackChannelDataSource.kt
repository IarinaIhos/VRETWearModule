package com.iarinaihos.vret.data.channel

import android.util.Log
import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import com.iarinaihos.vret.domain.model.CalibrationSummary

/**
 * Pretends a phone is connected and logs what would have been transmitted, so the whole
 * watch flow can be exercised on a single emulator without pairing a phone emulator
 * (which needs the Wear OS companion app and a Google account).
 *
 * Selected only when the build was assembled with `-PfakeSensors=true`.
 */
class LoopbackChannelDataSource : ChannelDataSource {

    private var ecgCount = 0
    private var ppgCount = 0
    private var hrCount = 0
    private var accelCount = 0

    override suspend fun discoverPhoneNodeId(): String = LOOPBACK_NODE

    override suspend fun openPpgChannel(phoneNodeId: String) {
        ppgCount = 0
        Log.i(TAG, "LOOPBACK opened PPG channel")
    }

    override suspend fun sendPpgPacket(packet: PpgPacket) {
        ppgCount++
        // PPG arrives many times a second; sampling the log keeps logcat readable.
        if (ppgCount % LOG_EVERY == 0) {
            Log.i(
                TAG,
                "LOOPBACK ppg #$ppgCount samples=${packet.green.size} " +
                    "green[0]=${packet.green.firstOrNull()} status=${packet.greenStatus.firstOrNull()}"
            )
        }
    }

    override suspend fun closePpgChannel() {
        Log.i(TAG, "LOOPBACK closed PPG channel after $ppgCount packets")
    }

    override suspend fun openAccelChannel(phoneNodeId: String) {
        accelCount = 0
        Log.i(TAG, "LOOPBACK opened motion channel")
    }

    override suspend fun sendAccelPacket(packet: AccelPacket) {
        accelCount++
        if (accelCount % LOG_EVERY == 0) {
            Log.i(
                TAG,
                "LOOPBACK accel #$accelCount samples=${packet.sampleCount} " +
                    "first=(${packet.x.firstOrNull()},${packet.y.firstOrNull()}," +
                    "${packet.z.firstOrNull()})"
            )
        }
    }

    override suspend fun closeAccelChannel() {
        Log.i(TAG, "LOOPBACK closed motion channel after $accelCount packets")
    }

    override suspend fun openEcgChannel(phoneNodeId: String) {
        ecgCount = 0
        Log.i(TAG, "LOOPBACK opened ECG channel")
    }

    override suspend fun sendEcgPacket(packet: EcgPacket) {
        ecgCount++
        if (ecgCount % LOG_EVERY == 0) {
            Log.i(
                TAG,
                "LOOPBACK ecg #$ecgCount samples=${packet.ecgMv.size} " +
                    "contact=${packet.hasContact} mv[0]=${packet.ecgMv.firstOrNull()}"
            )
        }
    }

    override suspend fun closeEcgChannel() {
        Log.i(TAG, "LOOPBACK closed ECG channel after $ecgCount packets")
    }

    override suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket) {
        hrCount++
        Log.i(TAG, "LOOPBACK hr #$hrCount bpm=${packet.hr} ibi=${packet.ibiList}")
    }

    override suspend fun sendCalibrationSummary(
        phoneNodeId: String,
        summary: CalibrationSummary
    ) {
        Log.i(TAG, "LOOPBACK calibration summary: $summary")
    }

    override suspend fun sendSessionState(phoneNodeId: String, state: String) {
        Log.i(TAG, "LOOPBACK state -> $state")
    }

    override suspend fun sendSensorError(phoneNodeId: String, code: String, message: String) {
        Log.w(TAG, "LOOPBACK sensor error $code: $message")
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val LOOPBACK_NODE = "loopback-node"
        const val LOG_EVERY = 10
    }
}

package com.iarinaihos.vret.data.channel

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import com.iarinaihos.vret.domain.model.CalibrationSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.io.OutputStream

class WearChannelDataSource(private val context: Context) : ChannelDataSource {

    // encodeDefaults matters: leadOff and the status lists carry defaults that the
    // phone needs to see explicitly.
    private val json = Json { encodeDefaults = true }

    private val ppgWriter = ChannelWriter(PATH_PPG)
    private val ecgWriter = ChannelWriter(PATH_ECG)
    private val accelWriter = ChannelWriter(PATH_ACCEL)

    override suspend fun discoverPhoneNodeId(): String? = try {
        Wearable.getCapabilityClient(context)
            .getCapability(PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .await()
            .nodes
            .firstOrNull()
            ?.id
    } catch (e: Exception) {
        Log.e(TAG, "Phone discovery failed: ${e.message}")
        null
    }

    override suspend fun openPpgChannel(phoneNodeId: String) = ppgWriter.open(phoneNodeId)

    override suspend fun sendPpgPacket(packet: PpgPacket) =
        ppgWriter.write(json.encodeToString(packet))

    override suspend fun closePpgChannel() = ppgWriter.close()

    override suspend fun openAccelChannel(phoneNodeId: String) = accelWriter.open(phoneNodeId)

    override suspend fun sendAccelPacket(packet: AccelPacket) =
        accelWriter.write(json.encodeToString(packet))

    override suspend fun closeAccelChannel() = accelWriter.close()

    override suspend fun openEcgChannel(phoneNodeId: String) = ecgWriter.open(phoneNodeId)

    override suspend fun sendEcgPacket(packet: EcgPacket) =
        ecgWriter.write(json.encodeToString(packet))

    override suspend fun closeEcgChannel() = ecgWriter.close()

    override suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket) =
        sendMessage(phoneNodeId, PATH_HR, json.encodeToString(packet))

    override suspend fun sendCalibrationSummary(
        phoneNodeId: String,
        summary: CalibrationSummary
    ) = sendMessage(phoneNodeId, PATH_CALIBRATION, json.encodeToString(summary))

    override suspend fun sendSessionState(phoneNodeId: String, state: String) =
        sendMessage(phoneNodeId, PATH_STATE, JsonObject(mapOf("state" to JsonPrimitive(state))).toString())

    override suspend fun sendSensorError(phoneNodeId: String, code: String, message: String) =
        sendMessage(
            phoneNodeId,
            PATH_ERROR,
            JsonObject(
                mapOf(
                    "code" to JsonPrimitive(code),
                    "message" to JsonPrimitive(message)
                )
            ).toString()
        )

    private suspend fun sendMessage(nodeId: String, path: String, payload: String) {
        try {
            Wearable.getMessageClient(context)
                .sendMessage(nodeId, path, payload.toByteArray(Charsets.UTF_8))
                .await()
        } catch (e: Exception) {
            Log.w(TAG, "Send on $path failed: ${e.message}")
        }
    }

    /**
     * Newline-delimited JSON over a single channel, matching the phone's line-based reader.
     * Serialised writes keep interleaved packets from corrupting the stream.
     */
    private inner class ChannelWriter(private val path: String) {

        private val mutex = Mutex()
        private var channel: ChannelClient.Channel? = null
        private var stream: OutputStream? = null

        /**
         * Bounded, because these two awaits have no timeout of their own.
         *
         * `openChannel` and `getOutputStream` wait indefinitely on a phone that is gone,
         * reinstalling, or simply not listening on this path. The caller holds the session's
         * transition lock while this runs, so an indefinite wait does not merely fail to open a
         * channel — it wedges the state machine, and every later START and STOP queues behind it
         * with nothing logged anywhere. That is exactly how a phone reinstall took the watch
         * down mid-session.
         *
         * A timeout turns that into a channel that failed to open, which the session can survive
         * and a log can explain.
         */
        suspend fun open(nodeId: String) {
            mutex.withLock {
                if (channel != null) {
                    Log.d(TAG, "Channel $path is already open - reusing it")
                    return@withLock
                }
                try {
                    val client = Wearable.getChannelClient(context)
                    Log.d(TAG, "Opening channel $path to $nodeId")
                    withTimeout(OPEN_TIMEOUT_MS) {
                        val opened = client.openChannel(nodeId, path).await()
                        channel = opened
                        stream = client.getOutputStream(opened).await()
                    }
                    Log.d(TAG, "Opened channel $path")
                } catch (e: TimeoutCancellationException) {
                    Log.e(
                        TAG,
                        "Channel $path did not open within ${OPEN_TIMEOUT_MS}ms - the phone may " +
                            "be unreachable or not listening on this path"
                    )
                    closeLocked()
                } catch (e: CancellationException) {
                    // Someone cancelled us rather than the clock running out; do not swallow it.
                    closeLocked()
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Could not open channel $path: ${e.message}")
                    closeLocked()
                }
            }
        }

        suspend fun write(line: String) {
            mutex.withLock {
                val out = stream ?: return@withLock
                try {
                    out.write((line + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                } catch (e: IOException) {
                    Log.w(TAG, "Write on $path failed, closing: ${e.message}")
                    closeLocked()
                }
            }
        }

        suspend fun close() {
            mutex.withLock { closeLocked() }
        }

        private suspend fun closeLocked() {
            runCatching { stream?.close() }
            stream = null
            val open = channel ?: return
            channel = null
            runCatching { Wearable.getChannelClient(context).close(open).await() }
        }
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val PHONE_CAPABILITY = "vret_phone_app"
        const val PATH_PPG = "/ppg"
        const val PATH_ECG = "/ecg"
        const val PATH_ACCEL = "/accel"

        /**
         * Generous for a healthy pairing over Bluetooth, short enough that a therapist watching
         * a stalled start learns something within a few seconds.
         */
        const val OPEN_TIMEOUT_MS = 8_000L
        const val PATH_HR = "/hr"
        const val PATH_CALIBRATION = "/calibration"
        const val PATH_STATE = "/state"
        const val PATH_ERROR = "/sensor_error"
    }
}

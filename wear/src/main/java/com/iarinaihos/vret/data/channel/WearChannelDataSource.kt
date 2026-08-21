package com.iarinaihos.vret.data.channel

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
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
    private val json = Json { encodeDefaults = true }

    private val ppgWriter = ChannelWriter(PATH_PPG)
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

    override suspend fun sendHrPacket(phoneNodeId: String, packet: HrPacket) =
        sendMessage(phoneNodeId, PATH_HR, json.encodeToString(packet))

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

    // Writes are serialised so interleaved packets cannot corrupt the stream
    private inner class ChannelWriter(private val path: String) {

        private val mutex = Mutex()
        private var channel: ChannelClient.Channel? = null
        private var stream: OutputStream? = null

        /** openChannel and getOutputStream wait forever when the phone is unreachable or not
         * listening on this path - the Wearable API has no deadline of its own. open() runs
         * while the repository holds its transition lock, so an endless wait here would also
         * block every later command (including STOP) behind that lock. The timeout turns
         * "stuck forever" into a logged failure the session can react to*/
        suspend fun open(nodeId: String) {
            mutex.withLock {
                if (channel != null) return@withLock
                try {
                    val client = Wearable.getChannelClient(context)
                    withTimeout(OPEN_TIMEOUT_MS) {
                        val opened = client.openChannel(nodeId, path).await()
                        channel = opened
                        stream = client.getOutputStream(opened).await()
                    }
                } catch (e: TimeoutCancellationException) {
                    Log.e(
                        TAG,
                        "Channel $path did not open within ${OPEN_TIMEOUT_MS}ms - the phone may " +
                            "be unreachable or not listening on this path"
                    )
                    closeLocked()
                } catch (e: CancellationException) {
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
        const val PATH_ACCEL = "/accel"
        const val OPEN_TIMEOUT_MS = 8_000L
        const val PATH_HR = "/hr"
        const val PATH_STATE = "/state"
        const val PATH_ERROR = "/sensor_error"
    }
}

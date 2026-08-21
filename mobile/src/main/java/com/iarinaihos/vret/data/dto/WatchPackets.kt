package com.iarinaihos.vret.data.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Phone-side copies of the packets the watch sends. The two modules declare them separately,
 * so the field names must stay identical to the wear module; tests check this*/

@Serializable
data class PpgPacketDto(
    val timestampMs: Long,
    val endTimestampMs: Long = 0L,
    val green: List<Int> = emptyList(),
    val ir: List<Int> = emptyList(),
    val red: List<Int> = emptyList(),
    val greenStatus: List<Int> = emptyList()
)

/** Acceleration in raw sensor counts; the phone converts to g using the configured gravity
 * reference (MotionConfig.GRAVITY_COUNTS)*/
@Serializable
data class AccelPacketDto(
    val timestampMs: Long,
    val endTimestampMs: Long = 0L,
    val x: List<Int> = emptyList(),
    val y: List<Int> = emptyList(),
    val z: List<Int> = emptyList()
) {
    /** Shortest axis length, so a truncated batch cannot index past another axis*/
    val sampleCount: Int get() = minOf(x.size, y.size, z.size)
}

@Serializable
data class HrPacketDto(
    val timestampMs: Long,
    val hr: Int,
    val hrStatus: Int = 1,
    val ibiList: List<Int> = emptyList()
) {
    val isValid: Boolean get() = hrStatus == 1
}

@Serializable
data class WatchStateDto(val state: String = "IDLE")

@Serializable
data class SensorErrorDto(val code: String = "", val message: String = "")

/** Unknown keys are ignored so the watch can add fields without breaking older phone builds*/
object WatchJson {

    private val json = Json { ignoreUnknownKeys = true }

    fun ppg(raw: String): PpgPacketDto? = decode(raw)
    fun accel(raw: String): AccelPacketDto? = decode(raw)
    fun hr(raw: String): HrPacketDto? = decode(raw)
    fun watchState(raw: String): WatchStateDto? = decode(raw)
    fun sensorError(raw: String): SensorErrorDto? = decode(raw)

    private inline fun <reified T> decode(raw: String): T? = try {
        json.decodeFromString<T>(raw)
    } catch (e: Exception) {
        android.util.Log.w("VRET", "Could not parse ${T::class.simpleName}: ${e.message}")
        null
    }
}

package com.iarinaihos.vret.data.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Phone-side mirrors of the packets the watch transmits.
 *
 * The two modules deliberately declare these separately - they share no code - so the field
 * names here are a contract with the wear module that only a test can enforce.
 */

@Serializable
data class PpgPacketDto(
    val timestampMs: Long,
    val endTimestampMs: Long = 0L,
    val green: List<Int> = emptyList(),
    val ir: List<Int> = emptyList(),
    val red: List<Int> = emptyList(),
    val greenStatus: List<Int> = emptyList()
)

/**
 * Wrist acceleration, in whatever counts the watch's sensor reports.
 *
 * Converting to g is done here on the phone rather than on the watch, because the scale is
 * device-specific and the reference has to be configurable — see `MotionConfig.GRAVITY_COUNTS`.
 */
@Serializable
data class AccelPacketDto(
    val timestampMs: Long,
    val endTimestampMs: Long = 0L,
    val x: List<Int> = emptyList(),
    val y: List<Int> = emptyList(),
    val z: List<Int> = emptyList()
) {
    /** Shortest axis, so a truncated batch cannot index past the end of another axis. */
    val sampleCount: Int get() = minOf(x.size, y.size, z.size)
}

@Serializable
data class EcgPacketDto(
    val timestampMs: Long,
    val endTimestampMs: Long = 0L,
    val ecgMv: List<Float> = emptyList(),
    val sequence: List<Int> = emptyList(),
    val leadOff: Int = 1
) {
    val hasContact: Boolean get() = leadOff == 0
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
data class CalibrationSummaryDto(
    val startedAtMs: Long = 0L,
    val endedAtMs: Long = 0L,
    val sampleCount: Int = 0,
    val samplingHz: Int = 500,
    val contactLossCount: Int = 0,
    val complete: Boolean = false
)

@Serializable
data class WatchStateDto(val state: String = "IDLE")

@Serializable
data class SensorErrorDto(val code: String = "", val message: String = "")

/**
 * Unknown keys are ignored so the watch can add fields without breaking an older phone build.
 */
object WatchJson {

    private val json = Json { ignoreUnknownKeys = true }

    fun ppg(raw: String): PpgPacketDto? = decode(raw)
    fun accel(raw: String): AccelPacketDto? = decode(raw)
    fun ecg(raw: String): EcgPacketDto? = decode(raw)
    fun hr(raw: String): HrPacketDto? = decode(raw)
    fun calibrationSummary(raw: String): CalibrationSummaryDto? = decode(raw)
    fun watchState(raw: String): WatchStateDto? = decode(raw)
    fun sensorError(raw: String): SensorErrorDto? = decode(raw)

    private inline fun <reified T> decode(raw: String): T? = try {
        json.decodeFromString<T>(raw)
    } catch (e: Exception) {
        android.util.Log.w("VRET", "Could not parse ${T::class.simpleName}: ${e.message}")
        null
    }
}

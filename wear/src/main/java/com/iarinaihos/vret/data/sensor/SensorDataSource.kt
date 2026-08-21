package com.iarinaihos.vret.data.sensor

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

interface SensorDataSource {

    /** Tracker and service failures, surfaced so the therapist sees them instead of silence */
    val errors: Flow<SensorError>

    fun getPpgFlow(): Flow<PpgPacket>
    fun getHrFlow(): Flow<HrPacket>
    fun getAccelFlow(): Flow<AccelPacket>

    /** Suspends until the Health Tracking Service is connected. Throws [SensorException] */
    suspend fun connect()

    suspend fun startPpg()

    suspend fun startHr()

    /** Motion context for the PPG windows; not a clinical signal in its own right */
    suspend fun startAccel()

    /** The HR tracker holds inter-beat intervals back while the watch dozes, a flush forces
     * delivery of the data that was buffering*/
    suspend fun flush()

    suspend fun stopAll()

    fun disconnect()
}

@Serializable
data class PpgPacket(
    val timestampMs: Long,
    val endTimestampMs: Long,
    val green: List<Int>,
    val ir: List<Int>,
    val red: List<Int>,
    /** Per-sample GREEN_STATUS, so bad samples can be masked downstream */
    val greenStatus: List<Int> = emptyList()
)

@Serializable
data class AccelPacket(
    val timestampMs: Long,
    val endTimestampMs: Long,
    val x: List<Int>,
    val y: List<Int>,
    val z: List<Int>
) {
    /** Shortest axis length, so a truncated batch cannot index past another axis */
    val sampleCount: Int get() = minOf(x.size, y.size, z.size)
}

@Serializable
data class HrPacket(
    val timestampMs: Long,
    val hr: Int,
    val hrStatus: Int = HR_STATUS_VALID,
    /** Inter-beat intervals the sensor itself marked valid, in milliseconds */
    val ibiList: List<Int> = emptyList()
) {
    val isValid: Boolean get() = hrStatus == HR_STATUS_VALID

    companion object {
        const val HR_STATUS_VALID = 1
    }
}

sealed class SensorError(val code: String, val message: String) {

    data object PermissionDenied : SensorError(
        "PERMISSION_DENIED",
        /** Newer watches gate the sensors behind READ_HEART_RATE, therefore BODY_SENSORS alone is
         * insufficient there*/
        "Sensor access denied on the watch. Grant heart rate access " +
            "(READ_HEART_RATE, or Body sensors on older watches)."
    )

    data object SdkPolicyViolation : SensorError(
        "SDK_POLICY",
        "Samsung Health rejected the request under its SDK policy."
    )

    class TrackerUnsupported(tracker: String) : SensorError(
        "TRACKER_UNSUPPORTED",
        "$tracker is not supported on this watch."
    )

    class ServiceUnavailable(detail: String) : SensorError("SERVICE_UNAVAILABLE", detail)
}

class SensorException(
    val error: SensorError,
    cause: Throwable? = null
) : Exception(error.message, cause)

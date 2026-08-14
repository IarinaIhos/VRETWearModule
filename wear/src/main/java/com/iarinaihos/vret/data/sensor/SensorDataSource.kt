package com.iarinaihos.vret.data.sensor

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

interface SensorDataSource {

    /** Tracker and service failures, surfaced so the therapist sees them instead of silence. */
    val errors: Flow<SensorError>

    fun getPpgFlow(): Flow<PpgPacket>
    fun getHrFlow(): Flow<HrPacket>
    fun getEcgFlow(): Flow<EcgPacket>
    fun getAccelFlow(): Flow<AccelPacket>

    /** Suspends until the Health Tracking Service is connected. Throws [SensorException]. */
    suspend fun connect()

    fun isConnected(): Boolean

    fun supportsEcg(): Boolean

    /**
     * ECG_ON_DEMAND yields invalid values when a continuous tracker is running alongside it,
     * so this throws unless PPG and HR have been stopped first. It also runs for at most
     * 30 seconds and only while the app is in the foreground.
     */
    suspend fun startEcg()

    suspend fun startPpg()

    suspend fun startHr()

    /**
     * Runs alongside PPG for the whole session.
     *
     * Not a clinical signal: it exists to say how much the wrist was moving while each PPG
     * window was captured, so a window corrupted by movement can be down-weighted instead of
     * being read as a physiological change.
     */
    suspend fun startAccel()

    /**
     * Asks the active trackers to deliver whatever they are holding.
     *
     * The heart rate tracker batches inter-beat intervals while the watch dozes and releases
     * them in bursts of a minute or more. No data is lost, but a therapist watching live needs
     * them as they happen, so delivery is forced on a short cycle during a session.
     */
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
    /** Per-sample GREEN_STATUS. Green drives HRV, so bad samples must be maskable downstream. */
    val greenStatus: List<Int> = emptyList()
)

/**
 * A batch of wrist acceleration, shaped deliberately like [PpgPacket].
 *
 * Same batch envelope — `timestampMs`, `endTimestampMs`, parallel per-sample lists — so the
 * phone can spread its samples across the reported interval with exactly the code that already
 * timestamps PPG. Alignment between the two streams is what the whole motion-weighting scheme
 * rests on, and it is far easier to trust when both sides use one implementation than when two
 * similar ones have to be kept in agreement.
 *
 * Axes are transported raw. Their scale is device-specific, so converting to g is the phone's
 * job, where the reference can be configured and logged rather than compiled in on the watch.
 */
@Serializable
data class AccelPacket(
    val timestampMs: Long,
    val endTimestampMs: Long,
    val x: List<Int>,
    val y: List<Int>,
    val z: List<Int>
) {
    /** Shortest axis length, so a truncated batch cannot index past the end of another axis. */
    val sampleCount: Int get() = minOf(x.size, y.size, z.size)
}

@Serializable
data class HrPacket(
    val timestampMs: Long,
    val hr: Int,
    /** HEART_RATE_STATUS. [HR_STATUS_VALID] means a good reading; other values mean poor contact. */
    val hrStatus: Int = HR_STATUS_VALID,
    /** Inter-beat intervals the sensor itself marked valid, in milliseconds. */
    val ibiList: List<Int> = emptyList()
) {
    val isValid: Boolean get() = hrStatus == HR_STATUS_VALID

    companion object {
        const val HR_STATUS_VALID = 1
    }
}

/**
 * A batch of the raw ECG waveform. R-peak detection deliberately happens on the phone,
 * where there is CPU budget for it - the watch only transports samples.
 */
@Serializable
data class EcgPacket(
    val timestampMs: Long,
    val endTimestampMs: Long,
    /** Waveform amplitude in millivolts, sampled at [ECG_SAMPLING_HZ]. */
    val ecgMv: List<Float>,
    val sequence: List<Int> = emptyList(),
    /** LEAD_OFF: zero once the finger completes the circuit on the crown. */
    val leadOff: Int = LEAD_OFF_DETACHED
) {
    val hasContact: Boolean get() = leadOff == LEAD_OFF_ATTACHED

    companion object {
        const val ECG_SAMPLING_HZ = 500
        const val LEAD_OFF_ATTACHED = 0
        const val LEAD_OFF_DETACHED = 1
    }
}

sealed class SensorError(val code: String, val message: String) {

    data object PermissionDenied : SensorError(
        "PERMISSION_DENIED",
        // Names both permissions on purpose: newer watches gate the sensors behind
        // READ_HEART_RATE and BODY_SENSORS alone is silently insufficient, which is
        // otherwise a confusing failure to diagnose.
        "Sensor access denied on the watch. Grant heart rate access " +
            "(READ_HEART_RATE, or Body sensors on older watches)."
    )

    data object SdkPolicyViolation : SensorError(
        "SDK_POLICY",
        "Samsung Health rejected the request under its SDK policy."
    )

    data object ConcurrentTracker : SensorError(
        "CONCURRENT_TRACKER",
        "ECG cannot run while PPG or heart rate are active."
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

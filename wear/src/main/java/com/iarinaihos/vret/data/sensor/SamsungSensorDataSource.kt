package com.iarinaihos.vret.data.sensor

import android.content.Context
import android.util.Log
import com.samsung.android.service.health.tracking.ConnectionListener
import com.samsung.android.service.health.tracking.HealthTracker
import com.samsung.android.service.health.tracking.HealthTrackerException
import com.samsung.android.service.health.tracking.HealthTrackingService
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import com.samsung.android.service.health.tracking.data.PpgType
import com.samsung.android.service.health.tracking.data.ValueKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

class SamsungSensorDataSource(private val context: Context) : SensorDataSource {

    private val trackerLock = Mutex()

    @Volatile
    private var healthTrackingService: HealthTrackingService? = null
    private var connectionResult: CompletableDeferred<Unit>? = null

    private var ppgTracker: HealthTracker? = null
    private var hrTracker: HealthTracker? = null
    private var ecgTracker: HealthTracker? = null
    private var accelTracker: HealthTracker? = null

    @Volatile private var ppgKeysLogged = false
    @Volatile private var hrKeysLogged = false
    @Volatile private var accelKeysLogged = false

    /** Accumulated only until the gravity reference has been reported, then discarded. */
    private val calibrationSamples = mutableListOf<Triple<Int, Int, Int>>()
    private var calibrationStartedAtMs = 0L
    private var calibrationLastAtMs = 0L

    private val _ppgFlow = MutableSharedFlow<PpgPacket>(extraBufferCapacity = PPG_BUFFER)
    private val _hrFlow = MutableSharedFlow<HrPacket>(extraBufferCapacity = HR_BUFFER)
    private val _ecgFlow = MutableSharedFlow<EcgPacket>(extraBufferCapacity = ECG_BUFFER)
    private val _accelFlow = MutableSharedFlow<AccelPacket>(extraBufferCapacity = ACCEL_BUFFER)
    private val _errors = MutableSharedFlow<SensorError>(extraBufferCapacity = ERROR_BUFFER)

    override val errors: Flow<SensorError> = _errors.asSharedFlow()
    override fun getPpgFlow(): Flow<PpgPacket> = _ppgFlow.asSharedFlow()
    override fun getHrFlow(): Flow<HrPacket> = _hrFlow.asSharedFlow()
    override fun getEcgFlow(): Flow<EcgPacket> = _ecgFlow.asSharedFlow()
    override fun getAccelFlow(): Flow<AccelPacket> = _accelFlow.asSharedFlow()

    private val connectionListener = object : ConnectionListener {
        override fun onConnectionSuccess() {
            Log.d(TAG, "Health Tracking Service connected")
            connectionResult?.complete(Unit)
        }

        override fun onConnectionEnded() {
            Log.d(TAG, "Health Tracking Service connection ended")
            healthTrackingService = null
        }

        override fun onConnectionFailed(e: HealthTrackerException) {
            val error = SensorError.ServiceUnavailable(describe(e))
            Log.e(TAG, "Health Tracking Service connection failed: ${error.message}")
            healthTrackingService = null
            _errors.tryEmit(error)
            connectionResult?.completeExceptionally(SensorException(error, e))
        }
    }

    override fun isConnected(): Boolean = healthTrackingService != null

    override fun supportsEcg(): Boolean = supports(HealthTrackerType.ECG_ON_DEMAND)

    /**
     * [HealthTrackingService.connectService] is asynchronous, so callers must wait for
     * [ConnectionListener] before asking for a tracker - otherwise every tracker request
     * races the connection and intermittently returns nothing.
     */
    override suspend fun connect() {
        trackerLock.withLock {
            // Logged: an already-connected service is the ordinary case, but silence here made
            // it impossible to tell a reused connection from one that never happened.
            if (healthTrackingService != null) {
                Log.d(TAG, "connect: reusing the existing health service connection")
                return
            }
            val pending = CompletableDeferred<Unit>()
            connectionResult = pending
            val service = HealthTrackingService(connectionListener, context)
            try {
                service.connectService()
                withTimeout(CONNECT_TIMEOUT_MS) { pending.await() }
                healthTrackingService = service
            } catch (e: TimeoutCancellationException) {
                runCatching { service.disconnectService() }
                fail(SensorError.ServiceUnavailable("Timed out connecting to Samsung Health."), e)
            } finally {
                connectionResult = null
            }
        }
    }

    override suspend fun startEcg() {
        trackerLock.withLock {
            val service = requireService()
            if (ecgTracker != null) return
            // The SDK returns invalid ECG values if a continuous tracker is running alongside it.
            if (ppgTracker != null || hrTracker != null) fail(SensorError.ConcurrentTracker)
            if (!supports(HealthTrackerType.ECG_ON_DEMAND)) {
                fail(SensorError.TrackerUnsupported("ECG_ON_DEMAND"))
            }
            ecgTracker = obtainTracker("ECG") {
                service.getHealthTracker(HealthTrackerType.ECG_ON_DEMAND)
            }.withListener("ECG") { emitEcg(it) }
        }
    }

    override suspend fun startPpg() {
        trackerLock.withLock {
            val service = requireService()
            // A live tracker means no listener is attached this time round, so nothing will
            // stream. Silent, that is indistinguishable from a sensor producing no signal.
            if (ppgTracker != null) {
                Log.w(TAG, "startPpg: a PPG tracker is already registered - not re-attaching")
                return
            }
            if (ecgTracker != null) fail(SensorError.ConcurrentTracker)

            // PPG_GREEN is a dedicated single-channel tracker whose data is keyed by
            // PpgGreenSet. It is preferred over PPG_CONTINUOUS + Set<PpgType>, which pairs
            // with PpgSet - mixing the two yields no error, just a stream of type defaults.
            // Green is also the only channel HRV needs.
            val useGreenTracker = supports(HealthTrackerType.PPG_GREEN)
            Log.i(
                TAG,
                "PPG tracker selection: PPG_GREEN supported=$useGreenTracker, " +
                    "PPG_CONTINUOUS supported=${supports(HealthTrackerType.PPG_CONTINUOUS)}"
            )

            ppgTracker = when {
                useGreenTracker -> obtainTracker("PPG_GREEN") {
                    service.getHealthTracker(HealthTrackerType.PPG_GREEN)
                }
                supports(HealthTrackerType.PPG_CONTINUOUS) -> obtainTracker("PPG") {
                    service.getHealthTracker(
                        HealthTrackerType.PPG_CONTINUOUS,
                        setOf(PpgType.GREEN, PpgType.IR, PpgType.RED)
                    )
                }
                else -> fail(SensorError.TrackerUnsupported("PPG"))
            }.withListener("PPG") { emitPpg(it) }
        }
    }

    override suspend fun startHr() {
        trackerLock.withLock {
            val service = requireService()
            if (hrTracker != null) return
            if (ecgTracker != null) fail(SensorError.ConcurrentTracker)
            if (!supports(HealthTrackerType.HEART_RATE_CONTINUOUS)) {
                fail(SensorError.TrackerUnsupported("HEART_RATE_CONTINUOUS"))
            }
            hrTracker = obtainTracker("HR") {
                service.getHealthTracker(HealthTrackerType.HEART_RATE_CONTINUOUS)
            }.withListener("HR") { emitHr(it) }
        }
    }

    /**
     * Never fails the session.
     *
     * Motion is an aid to interpreting PPG, not a clinical signal in its own right. A watch
     * whose accelerometer is unavailable should still record a session — every window simply
     * carries no motion score, and the weighting falls back to trusting them, which is exactly
     * the behaviour this system had before motion existed.
     */
    override suspend fun startAccel() {
        trackerLock.withLock {
            val service = requireService()
            if (accelTracker != null) {
                Log.w(TAG, "startAccel: an accelerometer tracker is already registered")
                return
            }
            if (!supports(HealthTrackerType.ACCELEROMETER)) {
                Log.w(TAG, "ACCELEROMETER unsupported - windows will carry no motion score")
                return
            }
            accelTracker = runCatching {
                service.getHealthTracker(HealthTrackerType.ACCELEROMETER)
            }.getOrNull()?.withListener("ACCEL") { emitAccel(it) }

            if (accelTracker == null) {
                Log.w(TAG, "Could not obtain the accelerometer tracker - continuing without it")
            } else {
                Log.i(TAG, "Accelerometer tracker started")
            }
        }
    }

    override suspend fun flush() {
        trackerLock.withLock {
            listOf(hrTracker, ppgTracker, accelTracker).forEach { tracker ->
                runCatching { tracker?.flush() }
                    .onFailure { Log.d(TAG, "flush failed: ${it.message}") }
            }
        }
    }

    override suspend fun stopAll() {
        trackerLock.withLock {
            ppgKeysLogged = false
            hrKeysLogged = false
            accelKeysLogged = false
            listOf(ppgTracker, hrTracker, ecgTracker, accelTracker).forEach { tracker ->
                runCatching { tracker?.unsetEventListener() }
                    .onFailure { Log.w(TAG, "unsetEventListener failed: ${it.message}") }
            }
            ppgTracker = null
            hrTracker = null
            ecgTracker = null
            accelTracker = null
        }
    }

    override fun disconnect() {
        val service = healthTrackingService ?: return
        healthTrackingService = null
        runCatching { service.disconnectService() }
            .onFailure { Log.w(TAG, "disconnectService failed: ${it.message}") }
    }

    private fun emitEcg(dataPoints: List<DataPoint>) {
        if (dataPoints.isEmpty()) return
        val millivolts = ArrayList<Float>(dataPoints.size)
        val sequence = ArrayList<Int>(dataPoints.size)
        var leadOff = EcgPacket.LEAD_OFF_DETACHED
        for (point in dataPoints) {
            millivolts.add(point.valueOrNull(ValueKey.EcgSet.ECG_MV) ?: continue)
            point.valueOrNull(ValueKey.EcgSet.SEQUENCE)?.let { sequence.add(it) }
            point.valueOrNull(ValueKey.EcgSet.LEAD_OFF)?.let { leadOff = it }
        }
        if (millivolts.isEmpty()) return
        _ecgFlow.tryEmit(
            EcgPacket(
                timestampMs = dataPoints.first().timestamp,
                endTimestampMs = dataPoints.last().timestamp,
                ecgMv = millivolts,
                sequence = sequence,
                leadOff = leadOff
            )
        )
    }

    private fun emitPpg(dataPoints: List<DataPoint>) {
        if (dataPoints.isEmpty()) return
        diagnosePpgKeys(dataPoints.first())

        val green = ArrayList<Int>(dataPoints.size)
        val ir = ArrayList<Int>(dataPoints.size)
        val red = ArrayList<Int>(dataPoints.size)
        val greenStatus = ArrayList<Int>(dataPoints.size)
        for (point in dataPoints) {
            // The SDK exposes the green channel under two different key sets depending on how
            // the tracker was requested. An absent key yields the type default rather than an
            // error, so reading the wrong one produces a silent stream of zeroes - which is
            // indistinguishable from a dead sensor unless both are tried.
            val greenValue = point.valueOrNull(ValueKey.PpgSet.PPG_GREEN)
                ?.takeIf { it != 0 }
                ?: point.valueOrNull(ValueKey.PpgGreenSet.PPG_GREEN)
            greenValue?.let { green.add(it) }

            point.valueOrNull(ValueKey.PpgSet.PPG_IR)
                ?.takeIf { it != 0 }
                ?.let { ir.add(it) }
            point.valueOrNull(ValueKey.PpgSet.PPG_RED)
                ?.takeIf { it != 0 }
                ?.let { red.add(it) }

            val status = point.valueOrNull(ValueKey.PpgSet.GREEN_STATUS)
                ?: point.valueOrNull(ValueKey.PpgGreenSet.STATUS)
                ?: PPG_STATUS_UNKNOWN
            greenStatus.add(status)
        }
        if (green.isEmpty()) return
        _ppgFlow.tryEmit(
            PpgPacket(
                timestampMs = dataPoints.first().timestamp,
                endTimestampMs = dataPoints.last().timestamp,
                green = green,
                ir = ir,
                red = red,
                greenStatus = greenStatus
            )
        )
    }

    private fun emitHr(dataPoints: List<DataPoint>) {
        if (dataPoints.isEmpty()) return
        val point = dataPoints.first()
        diagnoseHrKeys(point)
        val hr = point.valueOrNull(ValueKey.HeartRateSet.HEART_RATE) ?: return
        val status = point.valueOrNull(ValueKey.HeartRateSet.HEART_RATE_STATUS)
            ?: HrPacket.HR_STATUS_VALID
        val ibi = point.valueOrNull(ValueKey.HeartRateSet.IBI_LIST).orEmpty()
        val ibiStatus = point.valueOrNull(ValueKey.HeartRateSet.IBI_STATUS_LIST).orEmpty()
        val validIbi = ibi.filterIndexed { index, value ->
            value != 0 && ibiStatus.getOrNull(index) == IBI_STATUS_VALID
        }
        // Emitted even when the status is poor, so a dropout shows as a gap on the
        // therapist's chart rather than a stale value that looks like real data.
        _hrFlow.tryEmit(HrPacket(point.timestamp, hr, status, validIbi))
    }

    /**
     * Transports the axes untouched.
     *
     * No magnitude, no gravity removal, no filtering here. The scale of these counts is
     * device-specific, and a watch that quietly converted them would hide the one number the
     * phone needs in order to calibrate its own conversion - the resting magnitude. Sending raw
     * counts keeps that visible and keeps the watch a transport, as it already is for ECG.
     */
    private fun emitAccel(dataPoints: List<DataPoint>) {
        if (dataPoints.isEmpty()) return
        diagnoseAccel(dataPoints)

        val x = ArrayList<Int>(dataPoints.size)
        val y = ArrayList<Int>(dataPoints.size)
        val z = ArrayList<Int>(dataPoints.size)
        for (point in dataPoints) {
            val ax = point.valueOrNull(ValueKey.AccelerometerSet.ACCELEROMETER_X) ?: continue
            val ay = point.valueOrNull(ValueKey.AccelerometerSet.ACCELEROMETER_Y) ?: continue
            val az = point.valueOrNull(ValueKey.AccelerometerSet.ACCELEROMETER_Z) ?: continue
            x.add(ax)
            y.add(ay)
            z.add(az)
        }
        if (x.isEmpty()) return

        _accelFlow.tryEmit(
            AccelPacket(
                timestampMs = dataPoints.first().timestamp,
                endTimestampMs = dataPoints.last().timestamp,
                x = x,
                y = y,
                z = z
            )
        )
    }

    /**
     * Measures the gravity reference, rather than sampling it.
     *
     * `GRAVITY_COUNTS` is the one value in the motion path that cannot be guessed - the SDK
     * reports raw device-specific integers - and every motion figure is wrong by a constant
     * factor until it is right. A single data point is far too noisy to set it from, so this
     * accumulates a few seconds and reports a distribution.
     *
     * Per-axis means are reported alongside the magnitude so orientation can be checked: turn
     * the wrist between runs and the axes should redistribute completely while the magnitude
     * stays put. If the magnitude moves with orientation, the axes are not what we think they
     * are and no threshold derived from them would mean anything.
     */
    private fun diagnoseAccel(dataPoints: List<DataPoint>) {
        if (accelKeysLogged) return

        for (point in dataPoints) {
            val ax = point.valueOrNull(ValueKey.AccelerometerSet.ACCELEROMETER_X) ?: continue
            val ay = point.valueOrNull(ValueKey.AccelerometerSet.ACCELEROMETER_Y) ?: continue
            val az = point.valueOrNull(ValueKey.AccelerometerSet.ACCELEROMETER_Z) ?: continue
            if (calibrationSamples.isEmpty()) calibrationStartedAtMs = point.timestamp
            calibrationSamples += Triple(ax, ay, az)
            calibrationLastAtMs = point.timestamp
        }

        val elapsed = calibrationLastAtMs - calibrationStartedAtMs
        if (calibrationSamples.size < MIN_GRAVITY_SAMPLES || elapsed < GRAVITY_WINDOW_MS) return

        accelKeysLogged = true
        val magnitudes = calibrationSamples.map { (x, y, z) ->
            kotlin.math.sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z)
        }
        val mean = magnitudes.average()
        val spread = kotlin.math.sqrt(magnitudes.sumOf { (it - mean) * (it - mean) } / magnitudes.size)
        val hz = if (elapsed > 0) (magnitudes.size - 1) * 1000.0 / elapsed else 0.0

        Log.i(
            TAG,
            ("GRAVITY REFERENCE over ${magnitudes.size} samples in ${elapsed}ms (%.1f Hz): " +
                "magnitude mean=%.1f sd=%.1f min=%.1f max=%.1f")
                .format(hz, mean, spread, magnitudes.min(), magnitudes.max())
        )
        Log.i(
            TAG,
            ("GRAVITY REFERENCE axis means: x=%.1f y=%.1f z=%.1f. " +
                "If the wrist was still, set MotionConfig.GRAVITY_COUNTS = %.0f")
                .format(
                    calibrationSamples.map { it.first }.average(),
                    calibrationSamples.map { it.second }.average(),
                    calibrationSamples.map { it.third }.average(),
                    mean
                )
        )
        calibrationSamples.clear()
    }

    private fun HealthTracker.withListener(
        label: String,
        onBatch: (List<DataPoint>) -> Unit
    ): HealthTracker = apply {
        setEventListener(object : HealthTracker.TrackerEventListener {
            override fun onDataReceived(dataPoints: MutableList<DataPoint>) = onBatch(dataPoints)
            override fun onFlushCompleted() = Unit
            override fun onError(error: HealthTracker.TrackerError?) =
                reportTrackerError(label, error)
        })
    }

    /**
     * Reports which key set actually carries values, once per session. An absent key returns
     * the type default rather than throwing, so without this a wrong key set is
     * indistinguishable from a sensor that produces nothing.
     */
    private fun diagnosePpgKeys(point: DataPoint) {
        if (ppgKeysLogged) return
        ppgKeysLogged = true
        Log.i(
            TAG,
            "PPG keys -> PpgSet.PPG_GREEN=${point.valueOrNull(ValueKey.PpgSet.PPG_GREEN)}, " +
                "PpgGreenSet.PPG_GREEN=${point.valueOrNull(ValueKey.PpgGreenSet.PPG_GREEN)}, " +
                "PpgSet.GREEN_STATUS=${point.valueOrNull(ValueKey.PpgSet.GREEN_STATUS)}, " +
                "PpgGreenSet.STATUS=${point.valueOrNull(ValueKey.PpgGreenSet.STATUS)}"
        )
    }

    private fun diagnoseHrKeys(point: DataPoint) {
        if (hrKeysLogged) return
        hrKeysLogged = true
        Log.i(
            TAG,
            "HR keys -> HEART_RATE=${point.valueOrNull(ValueKey.HeartRateSet.HEART_RATE)}, " +
                "STATUS=${point.valueOrNull(ValueKey.HeartRateSet.HEART_RATE_STATUS)}, " +
                "IBI=${point.valueOrNull(ValueKey.HeartRateSet.IBI_LIST)}, " +
                "timestamp=${point.timestamp}"
        )
    }

    private fun reportTrackerError(label: String, error: HealthTracker.TrackerError?) {
        val mapped = when (error) {
            HealthTracker.TrackerError.PERMISSION_ERROR -> SensorError.PermissionDenied
            HealthTracker.TrackerError.SDK_POLICY_ERROR -> SensorError.SdkPolicyViolation
            null -> SensorError.ServiceUnavailable("$label tracker reported an unknown error.")
        }
        Log.e(TAG, "$label tracker error: ${mapped.code}")
        _errors.tryEmit(mapped)
    }

    private fun supports(type: HealthTrackerType): Boolean {
        val service = healthTrackingService ?: return false
        return runCatching { service.trackingCapability.supportHealthTrackerTypes.contains(type) }
            .getOrDefault(false)
    }

    private fun requireService(): HealthTrackingService =
        healthTrackingService
            ?: fail(SensorError.ServiceUnavailable("Not connected to Samsung Health."))

    private inline fun obtainTracker(
        label: String,
        block: () -> HealthTracker?
    ): HealthTracker = runCatching(block).getOrNull()
        ?: fail(SensorError.ServiceUnavailable("Could not obtain the $label tracker."))

    private fun fail(error: SensorError, cause: Throwable? = null): Nothing {
        _errors.tryEmit(error)
        throw SensorException(error, cause)
    }

    private fun describe(e: HealthTrackerException): String = when (e.errorCode) {
        HealthTrackerException.PACKAGE_NOT_INSTALLED ->
            "Samsung Health is not installed on the watch."
        HealthTrackerException.OLD_PLATFORM_VERSION ->
            "The Samsung Health version on the watch is too old."
        else -> e.message ?: "Samsung Health is unavailable."
    }

    /** [DataPoint.getValue] both returns null and throws for absent keys, so guard against both. */
    private fun <T> DataPoint.valueOrNull(key: ValueKey<T>): T? =
        try {
            getValue(key)
        } catch (e: Exception) {
            null
        }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val PPG_BUFFER = 256
        const val ECG_BUFFER = 256
        const val HR_BUFFER = 32
        const val ACCEL_BUFFER = 256
        const val ERROR_BUFFER = 8

        /** Long enough that sensor noise averages out rather than being read as the value. */
        const val GRAVITY_WINDOW_MS = 5_000L
        const val MIN_GRAVITY_SAMPLES = 50
        const val PPG_STATUS_UNKNOWN = -1
        const val IBI_STATUS_VALID = 0
    }
}

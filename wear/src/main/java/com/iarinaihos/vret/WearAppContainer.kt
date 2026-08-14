package com.iarinaihos.vret

import android.content.Context
import android.util.Log
import com.iarinaihos.vret.data.channel.ChannelDataSource
import com.iarinaihos.vret.data.channel.LoopbackChannelDataSource
import com.iarinaihos.vret.data.channel.WearChannelDataSource
import com.iarinaihos.vret.data.sensor.FakeSensorDataSource
import com.iarinaihos.vret.data.sensor.SamsungSensorDataSource
import com.iarinaihos.vret.data.sensor.SensorDataSource
import com.iarinaihos.vret.domain.repository.SessionRepository
import com.iarinaihos.vret.domain.repository.SessionRepositoryImpl
import com.iarinaihos.vret.service.WearForegroundServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * One repository per process. The activity and the command listener service both need the
 * same instance: previously each built its own, so the watch UI observed a state machine
 * that nothing was driving and never left "WAITING".
 */
object WearAppContainer {

    /**
     * Where commands from the phone are carried out.
     *
     * It belongs to the process, not to the component that received the message.
     * `WearableListenerService` is destroyed within moments of `onMessageReceived` returning —
     * it is built for handlers that finish immediately — so a coroutine launched on a
     * service-owned scope is cancelled while it is still working. Starting a session is not an
     * immediate handler: it discovers the phone node, connects to the health service and opens
     * a channel, each an awaited round trip.
     *
     * The cancellation that caused was invisible. `CancellationException` is rethrown rather
     * than treated as a failure — correctly, since a cancelled coroutine has not failed — so
     * nothing was logged, no error state was published, and the watch went on displaying
     * whatever it showed before while the phone recorded two minutes of nothing.
     *
     * Never cancelled: a session outlives every component that can ask for one.
     */
    val commandScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var sessionRepository: SessionRepository? = null

    @Volatile
    private var sensorDataSource: SensorDataSource? = null

    /**
     * The sensor layer on its own, for diagnostics that must not drag a whole session with them.
     *
     * Measuring the gravity reference needs the accelerometer and nothing else — no calibration
     * profile, no phone, no PPG. Routing that through `startSession` would make a one-constant
     * measurement depend on every part of the system being healthy first, which is exactly
     * backwards when the constant is what the rest depends on.
     */
    fun getSensorDataSource(context: Context): SensorDataSource {
        val existing = sensorDataSource
        if (existing != null) return existing
        return synchronized(this) {
            sensorDataSource ?: createSensorDataSource(context.applicationContext).also {
                sensorDataSource = it
            }
        }
    }

    fun getSessionRepository(context: Context): SessionRepository {
        val existing = sessionRepository
        if (existing != null) return existing
        return synchronized(this) {
            sessionRepository ?: build(context.applicationContext).also {
                sessionRepository = it
            }
        }
    }

    private fun build(appContext: Context): SessionRepository = SessionRepositoryImpl(
        // Shared with the diagnostic accessor: two instances would mean two sets of trackers
        // competing for the same hardware.
        sensorDataSource = getSensorDataSource(appContext),
        channelDataSource = createChannelDataSource(appContext),
        serviceController = WearForegroundServiceController(appContext)
    )

    private fun createSensorDataSource(appContext: Context): SensorDataSource =
        if (BuildConfig.USE_FAKE_SENSORS) {
            Log.w(TAG, "Using synthetic sensors - this build cannot measure a real patient")
            FakeSensorDataSource()
        } else {
            SamsungSensorDataSource(appContext)
        }

    /**
     * Independent of the sensor choice: a paired emulator wants synthetic sensors but the
     * real Data Layer, so the phone side is genuinely exercised.
     */
    private fun createChannelDataSource(appContext: Context): ChannelDataSource =
        if (BuildConfig.USE_LOOPBACK_CHANNEL) {
            Log.w(TAG, "Loopback channel - nothing is sent to the phone")
            LoopbackChannelDataSource()
        } else {
            WearChannelDataSource(appContext)
        }

    private const val TAG = "VRET_WEAR"
}

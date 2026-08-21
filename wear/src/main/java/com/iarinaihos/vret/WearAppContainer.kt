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

object WearAppContainer {
    val commandScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var sessionRepository: SessionRepository? = null

    @Volatile
    private var sensorDataSource: SensorDataSource? = null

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
        // Shared with the diagnostic accessor: two instances would compete for the hardware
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

    /** Chosen independently of the sensor source, so a paired emulator can use synthetic sensors
     *     with the real Data Layer*/
    private fun createChannelDataSource(appContext: Context): ChannelDataSource =
        if (BuildConfig.USE_LOOPBACK_CHANNEL) {
            Log.w(TAG, "Loopback channel - nothing is sent to the phone")
            LoopbackChannelDataSource()
        } else {
            WearChannelDataSource(appContext)
        }

    private const val TAG = "VRET_WEAR"
}

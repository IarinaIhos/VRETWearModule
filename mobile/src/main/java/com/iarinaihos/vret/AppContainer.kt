package com.iarinaihos.vret

import android.content.Context
import android.util.Log
import com.iarinaihos.vret.data.channel.MobileChannelDataSourceImpl
import com.iarinaihos.vret.data.firebase.AuthRepository
import com.iarinaihos.vret.data.firebase.LiveSessionPublisher
import com.iarinaihos.vret.data.firebase.PatientRepository
import com.iarinaihos.vret.data.firebase.PresencePublisher
import com.iarinaihos.vret.data.firebase.SessionRecordRepository
import com.iarinaihos.vret.data.firebase.SessionSyncCoordinator
import com.iarinaihos.vret.data.message.MessageDataSource
import com.iarinaihos.vret.data.message.MessageDataSourceImpl
import com.iarinaihos.vret.data.simulation.SimulatedWatch
import com.iarinaihos.vret.domain.repository.CalibrationRepositoryImpl
import com.iarinaihos.vret.domain.repository.SessionRepositoryImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

object AppContainer {

    /** Channel readers run until the watch closes the channel, while the WearableListenerService
     * that receives onChannelOpened is destroyed moments after the callback returns.
     * Readers therefore run on this process-lifetime scope*/
    val channelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var authRepository: AuthRepository? = null
    private var messageDataSource: MessageDataSourceImpl? = null
    private var simulatedWatch: SimulatedWatch? = null
    private var channelDataSource: MobileChannelDataSourceImpl? = null
    private var calibrationRepository: CalibrationRepositoryImpl? = null
    private var sessionRepository: SessionRepositoryImpl? = null
    private var patientRepository: PatientRepository? = null
    private var sessionRecordRepository: SessionRecordRepository? = null
    private var livePublisher: LiveSessionPublisher? = null
    private var presencePublisher: PresencePublisher? = null
    private var sessionSync: SessionSyncCoordinator? = null

    fun getAuthRepository(): AuthRepository = synchronized(this) {
        authRepository ?: AuthRepository().also { authRepository = it }
    }

    fun getPatientRepository(): PatientRepository = synchronized(this) {
        patientRepository ?: PatientRepository().also { patientRepository = it }
    }

    fun getSessionRecordRepository(): SessionRecordRepository = synchronized(this) {
        sessionRecordRepository ?: SessionRecordRepository().also {
            sessionRecordRepository = it
        }
    }

    fun getLivePublisher(): LiveSessionPublisher = synchronized(this) {
        livePublisher ?: LiveSessionPublisher().also { livePublisher = it }
    }

    fun getPresencePublisher(context: Context): PresencePublisher = synchronized(this) {
        presencePublisher ?: PresencePublisher(context.applicationContext).also {
            presencePublisher = it
        }
    }

    /** Two coordinators would double every write and race each other on the sample chunk buffer =>
     * Single instance is used*/
    fun getSessionSync(context: Context): SessionSyncCoordinator = synchronized(this) {
        sessionSync ?: SessionSyncCoordinator(
            sessionRepository = getSessionRepository(context),
            calibrationRepository = getCalibrationRepository(),
            record = getSessionRecordRepository(),
            live = getLivePublisher(),
            presence = getPresencePublisher(context)
        ).also { sessionSync = it }
    }

    /** The real transport, used by the listener services regardless of simulation. */
    fun getMessageDataSource(context: Context): MessageDataSourceImpl = synchronized(this) {
        messageDataSource ?: MessageDataSourceImpl(context.applicationContext).also {
            messageDataSource = it
        }
    }

    fun getChannelDataSource(context: Context): MobileChannelDataSourceImpl = synchronized(this) {
        channelDataSource ?: MobileChannelDataSourceImpl(context.applicationContext).also {
            channelDataSource = it
        }
    }

    fun getCalibrationRepository(): CalibrationRepositoryImpl = synchronized(this) {
        calibrationRepository ?: CalibrationRepositoryImpl().also {
            calibrationRepository = it
        }
    }

    fun getSessionRepository(context: Context): SessionRepositoryImpl = synchronized(this) {
        sessionRepository ?: SessionRepositoryImpl(
            messageDataSource = createMessageSource(context),
            channelDataSource = getChannelDataSource(context),
            calibrationRepository = getCalibrationRepository()
        ).also {
            sessionRepository = it
        }
    }

    private fun createMessageSource(context: Context): MessageDataSource =
        if (BuildConfig.USE_SIMULATED_WATCH) {
            Log.w(TAG, "Simulated watch - no real device is connected")
            simulatedWatch ?: SimulatedWatch(getChannelDataSource(context)).also {
                simulatedWatch = it
            }
        } else {
            getMessageDataSource(context)
        }

    private const val TAG = "VRET"
}

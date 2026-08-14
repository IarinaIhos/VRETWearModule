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

    /**
     * Where streamed channels are read, for the life of the process.
     *
     * A channel reader runs until the watch closes the channel — minutes, a whole session. The
     * `WearableListenerService` that receives `onChannelOpened` is destroyed within moments of
     * that callback returning, so a scope owned by the service takes the reader down with it
     * partway through, and the watch is left writing into a stream nobody is draining.
     *
     * That failure is timing-dependent, which is what makes it so misleading: the same build
     * reads a full session one run and stalls the channel open the next. Reading on a
     * process-lifetime scope removes the race rather than making it rarer.
     */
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

    fun getAuthRepository(): AuthRepository =
        authRepository ?: AuthRepository().also { authRepository = it }

    fun getPatientRepository(): PatientRepository =
        patientRepository ?: PatientRepository().also { patientRepository = it }

    fun getSessionRecordRepository(): SessionRecordRepository =
        sessionRecordRepository ?: SessionRecordRepository().also {
            sessionRecordRepository = it
        }

    fun getLivePublisher(): LiveSessionPublisher =
        livePublisher ?: LiveSessionPublisher().also { livePublisher = it }

    fun getPresencePublisher(context: Context): PresencePublisher =
        presencePublisher ?: PresencePublisher(context.applicationContext).also {
            presencePublisher = it
        }

    /**
     * The one component that knows both the pipeline and the database. Single instance: two
     * would double every write and race each other on the sample chunk buffer.
     */
    fun getSessionSync(context: Context): SessionSyncCoordinator =
        sessionSync ?: SessionSyncCoordinator(
            sessionRepository = getSessionRepository(context),
            calibrationRepository = getCalibrationRepository(),
            record = getSessionRecordRepository(),
            live = getLivePublisher(),
            presence = getPresencePublisher(context)
        ).also { sessionSync = it }

    /** The real transport, used by the listener services regardless of simulation. */
    fun getMessageDataSource(context: Context): MessageDataSourceImpl =
        messageDataSource ?: MessageDataSourceImpl(context.applicationContext).also {
            messageDataSource = it
        }

    fun getChannelDataSource(context: Context): MobileChannelDataSourceImpl =
        channelDataSource ?: MobileChannelDataSourceImpl(context.applicationContext).also {
            channelDataSource = it
        }

    fun getCalibrationRepository(): CalibrationRepositoryImpl =
        calibrationRepository ?: CalibrationRepositoryImpl().also {
            calibrationRepository = it
        }

    fun getSessionRepository(context: Context): SessionRepositoryImpl =
        sessionRepository ?: SessionRepositoryImpl(
            messageDataSource = createMessageSource(context),
            channelDataSource = getChannelDataSource(context),
            calibrationRepository = getCalibrationRepository()
        ).also {
            sessionRepository = it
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

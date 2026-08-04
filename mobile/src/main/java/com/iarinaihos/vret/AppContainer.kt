package com.iarinaihos.vret

import android.content.Context
import android.util.Log
import com.iarinaihos.vret.data.channel.MobileChannelDataSourceImpl
import com.iarinaihos.vret.data.firebase.AuthRepository
import com.iarinaihos.vret.data.message.MessageDataSource
import com.iarinaihos.vret.data.message.MessageDataSourceImpl
import com.iarinaihos.vret.data.simulation.SimulatedWatch
import com.iarinaihos.vret.domain.repository.CalibrationRepositoryImpl
import com.iarinaihos.vret.domain.repository.SessionRepositoryImpl

object AppContainer {

    private var authRepository: AuthRepository? = null
    private var messageDataSource: MessageDataSourceImpl? = null
    private var simulatedWatch: SimulatedWatch? = null
    private var channelDataSource: MobileChannelDataSourceImpl? = null
    private var calibrationRepository: CalibrationRepositoryImpl? = null
    private var sessionRepository: SessionRepositoryImpl? = null

    fun getAuthRepository(): AuthRepository =
        authRepository ?: AuthRepository().also { authRepository = it }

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

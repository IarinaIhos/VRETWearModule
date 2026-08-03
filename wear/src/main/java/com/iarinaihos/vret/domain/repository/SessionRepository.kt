package com.iarinaihos.vret.domain.repository

import com.iarinaihos.vret.domain.model.SessionState
import kotlinx.coroutines.flow.StateFlow

interface SessionRepository {
    val sessionState: StateFlow<SessionState>
    suspend fun beginCalibration()
    suspend fun startSession()
    suspend fun pauseSession()
    suspend fun resumeSession()
    suspend fun stopSession()
}

/**
 * Lets the repository own the foreground service lifecycle without holding a Context.
 * The service keeps the continuous trackers alive once the watch screen turns off.
 */
interface ForegroundServiceController {
    fun start()
    fun stop()
}

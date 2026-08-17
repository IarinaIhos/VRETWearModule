package com.iarinaihos.vret.domain.repository

import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.SessionPhase
import com.iarinaihos.vret.domain.model.SessionSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface SessionRepository {

    val sessionPhase: StateFlow<SessionPhase>

    /** Watch-reported state, so the therapist sees what the watch is actually doing. */
    val watchState: StateFlow<String>

    /** Most recent computed reading; null until the first window fills. */
    val latestSample: StateFlow<BiometricSample?>

    /** Every computed reading, for charting. */
    fun getLiveBiometrics(): Flow<BiometricSample>

    /** Threshold breaches, already de-duplicated by the evaluator. */
    fun getAlerts(): Flow<Alert>

    /** Recent raw PPG green samples, for the live waveform display. */
    val ppgWaveform: StateFlow<List<Int>>

    /** The watch's own validated heart rate, kept as an independent cross-check against PPG. */
    val watchHeartRate: StateFlow<Int?>

    /** Human-readable sensor problems reported by the watch. */
    val sensorError: StateFlow<String?>

    /** Countdown shown while the resting baseline capture is running. */
    val calibrationSecondsRemaining: StateFlow<Int>

    /**
     * Record of the most recently completed session, available as soon as it stops. Storage
     * agnostic - this is the object a database write or an exported report is built from.
     */
    val lastSessionSummary: StateFlow<SessionSummary?>

    /**
     * @param moving false runs Phase A, the seated resting capture. True runs Phase B: the
     *   patient stands or walks slowly under the specialist's guidance, still calm, and the
     *   capture yields the activity-matched baseline plus this patient's own motion levels.
     *   Phase B requires Phase A to exist and never disturbs it on failure.
     */
    suspend fun beginCalibration(moving: Boolean = false)
    suspend fun startSession()
    suspend fun pauseSession()
    suspend fun resumeSession()
    suspend fun stopSession()
}

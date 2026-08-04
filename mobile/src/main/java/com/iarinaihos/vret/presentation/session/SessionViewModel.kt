package com.iarinaihos.vret.presentation.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.repository.CalibrationRepository
import com.iarinaihos.vret.domain.repository.SessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SessionViewModel(
    private val sessionRepository: SessionRepository,
    calibrationRepository: CalibrationRepository
) : ViewModel() {

    val phase = sessionRepository.sessionPhase
    val watchState = sessionRepository.watchState
    val latestSample = sessionRepository.latestSample
    val ppgWaveform = sessionRepository.ppgWaveform
    val watchHeartRate = sessionRepository.watchHeartRate
    val sensorError = sessionRepository.sensorError
    val calibrationSecondsRemaining = sessionRepository.calibrationSecondsRemaining

    val lastSessionSummary = sessionRepository.lastSessionSummary

    val profile = calibrationRepository.calibrationProfile
    val calibrationWaveform = calibrationRepository.calibrationWaveform
    val calibrationRrIntervals = calibrationRepository.calibrationRrIntervals

    private val _alerts = MutableStateFlow<List<Alert>>(emptyList())
    /** Most recent breaches, newest first. */
    val alerts: StateFlow<List<Alert>> = _alerts.asStateFlow()

    init {
        viewModelScope.launch {
            sessionRepository.getAlerts().collect { alert ->
                _alerts.value = (listOf(alert) + _alerts.value).take(MAX_ALERTS)
            }
        }
    }

    fun calibrate() = viewModelScope.launch { sessionRepository.beginCalibration() }
    fun start() = viewModelScope.launch { sessionRepository.startSession() }
    fun pause() = viewModelScope.launch { sessionRepository.pauseSession() }
    fun resume() = viewModelScope.launch { sessionRepository.resumeSession() }
    fun stop() = viewModelScope.launch { sessionRepository.stopSession() }

    fun clearAlerts() {
        _alerts.value = emptyList()
    }

    private companion object {
        const val MAX_ALERTS = 20
    }
}

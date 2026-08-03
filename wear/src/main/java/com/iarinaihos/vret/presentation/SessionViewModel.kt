package com.iarinaihos.vret.presentation

import androidx.lifecycle.ViewModel
import com.iarinaihos.vret.domain.model.SessionState
import com.iarinaihos.vret.domain.repository.SessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SessionViewModel(
    repository: SessionRepository
) : ViewModel() {

    /** Already a StateFlow owned by the repository, so it survives the activity going away. */
    val sessionState: StateFlow<SessionState> = repository.sessionState

    private val _sensorsGranted = MutableStateFlow(false)
    val sensorsGranted: StateFlow<Boolean> = _sensorsGranted.asStateFlow()

    fun onPermissionResult(granted: Boolean) {
        _sensorsGranted.value = granted
    }
}

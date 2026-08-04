package com.iarinaihos.vret.presentation.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.iarinaihos.vret.data.firebase.AuthRepository
import com.iarinaihos.vret.domain.model.AuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AuthViewModel(
    private val authRepository: AuthRepository
) : ViewModel() {

    val authState: StateFlow<AuthState> = authRepository.authState

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    fun signIn(email: String, password: String) {
        viewModelScope.launch {
            _isBusy.value = true
            authRepository.signIn(email, password)
            _isBusy.value = false
        }
    }

    fun signOut() = authRepository.signOut()
}

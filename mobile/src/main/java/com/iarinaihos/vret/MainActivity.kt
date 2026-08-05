package com.iarinaihos.vret

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.iarinaihos.vret.domain.model.AuthState
import com.iarinaihos.vret.presentation.auth.AuthViewModel
import com.iarinaihos.vret.presentation.auth.SignInScreen
import com.iarinaihos.vret.presentation.session.SessionScreen
import com.iarinaihos.vret.presentation.session.SessionViewModel
import com.iarinaihos.vret.presentation.theme.VretTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val factory = viewModelFactory {
            initializer {
                SessionViewModel(
                    sessionRepository = AppContainer.getSessionRepository(this@MainActivity),
                    calibrationRepository = AppContainer.getCalibrationRepository()
                )
            }
            initializer { AuthViewModel(AppContainer.getAuthRepository()) }
        }
        val provider = ViewModelProvider(this, factory)
        val sessionViewModel = provider[SessionViewModel::class.java]
        val authViewModel = provider[AuthViewModel::class.java]

        setContent {
            VretTheme {
                val authState by authViewModel.authState.collectAsStateWithLifecycle()
                val isBusy by authViewModel.isBusy.collectAsStateWithLifecycle()

                when (val state = authState) {
                    // The restored session arrives asynchronously; showing the sign-in form
                    // first would make a signed-in device look signed out on every launch.
                    is AuthState.Unknown -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }

                    is AuthState.SignedOut -> SignInScreen(
                        isBusy = isBusy,
                        errorMessage = null,
                        onSignIn = authViewModel::signIn
                    )

                    is AuthState.Failed -> SignInScreen(
                        isBusy = isBusy,
                        errorMessage = state.message,
                        onSignIn = authViewModel::signIn
                    )

                    is AuthState.SignedIn -> SessionScreen(sessionViewModel)
                }
            }
        }
    }
}

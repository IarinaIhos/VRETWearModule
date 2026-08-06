package com.iarinaihos.vret

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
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
import com.iarinaihos.vret.presentation.binding.PatientPickerScreen
import com.iarinaihos.vret.presentation.binding.SessionBindingViewModel
import com.iarinaihos.vret.presentation.session.SessionScreen
import com.iarinaihos.vret.presentation.session.SessionViewModel
import com.iarinaihos.vret.presentation.theme.VretTheme
import com.iarinaihos.vret.service.RelayForegroundService

class MainActivity : ComponentActivity() {

    /**
     * The relay's notification is the price of staying alive. Denying it does not stop the
     * service, but it does hide the one on-screen signal that the phone is still working.
     */
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Nothing to do either way; the service runs regardless. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNotificationPermission()
        RelayForegroundService.start(this)

        val factory = viewModelFactory {
            initializer {
                SessionViewModel(
                    sessionRepository = AppContainer.getSessionRepository(this@MainActivity),
                    calibrationRepository = AppContainer.getCalibrationRepository()
                )
            }
            initializer { AuthViewModel(AppContainer.getAuthRepository()) }
            initializer {
                SessionBindingViewModel(
                    sync = AppContainer.getSessionSync(this@MainActivity),
                    patients = AppContainer.getPatientRepository()
                )
            }
        }
        val provider = ViewModelProvider(this, factory)
        val sessionViewModel = provider[SessionViewModel::class.java]
        val authViewModel = provider[AuthViewModel::class.java]
        val bindingViewModel = provider[SessionBindingViewModel::class.java]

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

                    is AuthState.SignedIn -> {
                        val boundSessionId by bindingViewModel.boundSessionId
                            .collectAsStateWithLifecycle()

                        // The relay service owns starting the sync, so it keeps running when
                        // this Activity is gone. All that is left here is loading the list to
                        // choose from, and asking for the battery exemption once at deployment.
                        LaunchedEffect(state.therapist.id) {
                            bindingViewModel.load(state.therapist.id)
                            requestBatteryExemption()
                        }

                        if (boundSessionId == null) {
                            PatientPickerScreen(bindingViewModel)
                        } else {
                            SessionScreen(sessionViewModel)
                        }
                    }
                }
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * Doze and OEM battery management will otherwise throttle or kill the relay overnight,
     * which is exactly when nobody is present to notice.
     *
     * Asked once at deployment rather than nagged: if the therapist declines, the app still
     * works while in use, it just cannot be relied on unattended. Aggressive vendor settings
     * (Samsung's included) may still need turning off by hand - this exemption is necessary
     * but not always sufficient.
     */
    private fun requestBatteryExemption() {
        val power = getSystemService(PowerManager::class.java) ?: return
        if (power.isIgnoringBatteryOptimizations(packageName)) return

        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }
}

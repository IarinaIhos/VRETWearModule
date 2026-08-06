package com.iarinaihos.vret.presentation

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.iarinaihos.vret.WearAppContainer
import com.iarinaihos.vret.presentation.theme.VretWearTheme
import com.iarinaihos.vret.service.SensorForegroundService
import com.iarinaihos.vret.service.WearCommandListenerService
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: SessionViewModel

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        // Either permission is sufficient depending on the watch's OS version: newer watches
        // gate the sensors behind READ_HEART_RATE, older ones behind BODY_SENSORS.
        val granted = results[HEART_RATE_PERMISSION] == true ||
            results[Manifest.permission.BODY_SENSORS] == true ||
            hasSensorAccess()
        viewModel.onPermissionResult(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val repository = WearAppContainer.getSessionRepository(this)

        viewModel = ViewModelProvider(this, viewModelFactory {
            initializer { SessionViewModel(repository) }
        })[SessionViewModel::class.java]

        // Sensors fail with PERMISSION_ERROR until the health permissions are granted.
        requestSensorPermissions()

        // The foreground service is started from here, not from the command listener, because
        // Android forbids a background component from starting one. Once running it survives
        // the screen turning off, which is what lets a session continue unattended.
        lifecycleScope.launch {
            repository.sessionState.collect { state ->
                if (state.needsSensors) startSensorService() else stopSensorService()
            }
        }

        setContent {
            VretWearTheme {
                SessionScreen(viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isVisible = true
        // Whichever route brought the app forward, the prompt has served its purpose.
        getSystemService(NotificationManager::class.java)
            ?.cancel(WearCommandListenerService.CALIBRATION_NOTIFICATION_ID)
    }

    override fun onPause() {
        isVisible = false
        super.onPause()
    }

    private fun requestSensorPermissions() {
        val required = buildList {
            // Covers every tracker only on targetSdk 35 and below; kept for older watches.
            add(Manifest.permission.BODY_SENSORS)
            // One permission per sensor family, as the SDK requires from targetSdk 36.
            add(HEART_RATE_PERMISSION)
            add(PPG_PERMISSION)
            add(ECG_PERMISSION)
            // Declared but previously never requested, which left the health foreground
            // service unable to start mid-session.
            add(Manifest.permission.ACTIVITY_RECOGNITION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val missing = required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            viewModel.onPermissionResult(true)
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startSensorService() {
        val intent = Intent(this, SensorForegroundService::class.java)
        try {
            startForegroundService(intent)
            Log.i(TAG, "Sensor foreground service started - session survives screen off")
        } catch (e: Exception) {
            // Should not happen from a visible activity, but a failure here means the session
            // will stop when the watch sleeps, so it must be visible in the log.
            Log.e(TAG, "Could not start the sensor foreground service: ${e.message}")
        }
    }

    private fun stopSensorService() {
        runCatching { stopService(Intent(this, SensorForegroundService::class.java)) }
    }

    /** True when either the modern or the legacy sensor permission has been granted. */
    private fun hasSensorAccess(): Boolean =
        ContextCompat.checkSelfPermission(this, HEART_RATE_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        /**
         * Whether this activity is in front.
         *
         * Needed because there is no way to ask afterwards whether a background activity launch
         * succeeded: Android blocks them silently rather than throwing, so the only reliable
         * signal is the activity itself reporting that it arrived.
         */
        @Volatile
        var isVisible: Boolean = false
            private set

        private const val TAG = "VRET_WEAR"
        // Referenced by name rather than via Manifest.permission, which does not define them.
        const val HEART_RATE_PERMISSION = "android.permission.health.READ_HEART_RATE"
        const val PPG_PERMISSION = "android.permission.health.READ_OXYGEN_SATURATION"
        const val ECG_PERMISSION =
            "com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA"
    }
}

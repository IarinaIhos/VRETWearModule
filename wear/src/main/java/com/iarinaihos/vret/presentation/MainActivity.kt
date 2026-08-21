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
        // Newer watches gate the sensors behind READ_HEART_RATE, older ones behind BODY_SENSORS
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

        requestSensorPermissions()

        /** Started from the activity, not the command listener since Android forbids a background
         * component from starting a foreground service.*/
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
        getSystemService(NotificationManager::class.java)
            ?.cancel(WearCommandListenerService.COMMAND_NOTIFICATION_ID)
    }

    override fun onPause() {
        isVisible = false
        super.onPause()
    }

    private fun requestSensorPermissions() {
        val required = buildList {
            add(Manifest.permission.BODY_SENSORS)
            add(HEART_RATE_PERMISSION)
            add(PPG_PERMISSION)
            add(SAMSUNG_HEALTH_PERMISSION)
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
        } catch (e: Exception) {
            // A failure means the session stops when the watch sleeps.
            Log.e(TAG, "Could not start the sensor foreground service: ${e.message}")
        }
    }

    private fun stopSensorService() {
        runCatching { stopService(Intent(this, SensorForegroundService::class.java)) }
    }

    private fun hasSensorAccess(): Boolean =
        ContextCompat.checkSelfPermission(this, HEART_RATE_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        /** A background activity launch is blocked silently, so the activity reports its own
         * visibility, so this is the only reliable signal telling us the launch worked*/
        @Volatile
        var isVisible: Boolean = false
            private set

        private const val TAG = "VRET_WEAR"
        const val HEART_RATE_PERMISSION = "android.permission.health.READ_HEART_RATE"
        const val PPG_PERMISSION = "android.permission.health.READ_OXYGEN_SATURATION"
        /** Samsung's raw-sensor-data permission, required by some SDK versions */
        const val SAMSUNG_HEALTH_PERMISSION =
            "com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA"
    }
}

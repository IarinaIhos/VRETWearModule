package com.iarinaihos.vret.presentation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.wear.compose.material.MaterialTheme
import com.iarinaihos.vret.WearAppContainer

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: SessionViewModel

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.onPermissionResult(results[Manifest.permission.BODY_SENSORS] == true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val repository = WearAppContainer.getSessionRepository(this)

        viewModel = ViewModelProvider(this, viewModelFactory {
            initializer { SessionViewModel(repository) }
        })[SessionViewModel::class.java]

        // ECG and PPG both fail with PERMISSION_ERROR until BODY_SENSORS is granted at runtime.
        requestSensorPermissions()

        setContent {
            MaterialTheme {
                SessionScreen(viewModel)
            }
        }
    }

    private fun requestSensorPermissions() {
        val required = buildList {
            add(Manifest.permission.BODY_SENSORS)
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
}

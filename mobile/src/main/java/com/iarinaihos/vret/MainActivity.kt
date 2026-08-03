package com.iarinaihos.vret

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.iarinaihos.vret.presentation.session.SessionScreen
import com.iarinaihos.vret.presentation.session.SessionViewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sessionRepository = AppContainer.getSessionRepository(this)
        val calibrationRepository = AppContainer.getCalibrationRepository()

        val viewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                SessionViewModel(
                    sessionRepository = sessionRepository,
                    calibrationRepository = calibrationRepository
                )
            }
        })[SessionViewModel::class.java]

        setContent {
            MaterialTheme {
                SessionScreen(viewModel)
            }
        }
    }
}

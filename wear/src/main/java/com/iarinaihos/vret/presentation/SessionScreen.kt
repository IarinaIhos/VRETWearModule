package com.iarinaihos.vret.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.iarinaihos.vret.domain.model.SessionState

@Composable
fun SessionScreen(viewModel: SessionViewModel) {
    val state by viewModel.sessionState.collectAsStateWithLifecycle()
    val sensorsGranted by viewModel.sensorsGranted.collectAsStateWithLifecycle()

    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!sensorsGranted) {
                Text(
                    text = "SENSORS BLOCKED",
                    style = MaterialTheme.typography.title3,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Allow body sensor access to continue.",
                    style = MaterialTheme.typography.caption2,
                    textAlign = TextAlign.Center
                )
                return@Column
            }

            Text(
                text = state.headline(),
                style = MaterialTheme.typography.title2,
                textAlign = TextAlign.Center
            )

            state.detail()?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.caption2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

private fun SessionState.headline(): String = when (this) {
    is SessionState.Idle -> "WAITING"
    is SessionState.Calibrating -> "CALIBRATING ${secondsRemaining}s"
    is SessionState.Ready -> "READY"
    is SessionState.Active -> "ACTIVE"
    is SessionState.Paused -> "PAUSED"
    is SessionState.Stopped -> "SESSION ENDED"
    is SessionState.Error -> "PROBLEM"
}

private fun SessionState.detail(): String? = when (this) {
    is SessionState.Idle -> "Waiting for the therapist"
    // Driven by the ECG LEAD_OFF flag rather than just instructing and hoping.
    is SessionState.Calibrating -> if (hasContact) {
        "Hold still, keep your finger on the crown"
    } else {
        "Place a finger on the crown button"
    }
    is SessionState.Ready -> "Baseline captured"
    is SessionState.Active -> "Monitoring"
    is SessionState.Paused -> "Paused by the therapist"
    is SessionState.Stopped -> null
    is SessionState.Error -> message
}

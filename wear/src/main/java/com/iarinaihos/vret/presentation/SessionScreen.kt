package com.iarinaihos.vret.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.iarinaihos.vret.domain.model.SessionState
import com.iarinaihos.vret.presentation.theme.ActiveField
import com.iarinaihos.vret.presentation.theme.AlertRed
import com.iarinaihos.vret.presentation.theme.LightBlue
import com.iarinaihos.vret.presentation.theme.LightBlueSoft
import com.iarinaihos.vret.presentation.theme.NavyDeep
import com.iarinaihos.vret.presentation.theme.Orange

@Composable
fun SessionScreen(viewModel: SessionViewModel) {
    val state by viewModel.sessionState.collectAsStateWithLifecycle()
    val sensorsGranted by viewModel.sensorsGranted.collectAsStateWithLifecycle()

    // Monitoring inverts the palette so a session in progress is obvious without reading a word.
    val monitoring = state is SessionState.Active
    val background = if (monitoring) ActiveField else NavyDeep
    val headlineColor = when {
        monitoring -> Color.White
        state is SessionState.Error || !sensorsGranted -> AlertRed
        else -> Color.White
    }
    val detailColor = if (monitoring) Color.White else LightBlueSoft

    Scaffold(timeText = { TimeText() }) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(background),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (!sensorsGranted) {
                    StatusDot(color = AlertRed)
                    Text(
                        text = "SENSORS BLOCKED",
                        style = MaterialTheme.typography.title3,
                        color = AlertRed,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Allow body sensor access to continue.",
                        style = MaterialTheme.typography.caption2,
                        color = LightBlueSoft,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    return@Column
                }

                StatusDot(color = state.dotColor(monitoring))

                Text(
                    text = state.headline(),
                    style = MaterialTheme.typography.title2,
                    color = headlineColor,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                state.detail()?.let { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.caption2,
                        color = detailColor,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
    }
}

/** A colour-coded marker above the headline, readable before the text itself resolves. */
@Composable
private fun StatusDot(color: Color) {
    Box(
        modifier = Modifier
            .padding(bottom = 8.dp)
            .size(10.dp)
            .background(color = color, shape = CircleShape)
    )
}

private fun SessionState.dotColor(monitoring: Boolean): Color = when (this) {
    is SessionState.Active -> if (monitoring) Color.White else Orange
    is SessionState.Calibrating -> Orange
    is SessionState.Ready -> LightBlue
    is SessionState.Paused -> Orange
    is SessionState.Error -> AlertRed
    is SessionState.Idle, is SessionState.Stopped -> LightBlueSoft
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
    is SessionState.Calibrating -> "Sit still, rest your arms"
    is SessionState.Ready -> "Baseline captured"
    is SessionState.Active -> "Monitoring"
    is SessionState.Paused -> "Paused by the therapist"
    is SessionState.Stopped -> null
    is SessionState.Error -> message
}

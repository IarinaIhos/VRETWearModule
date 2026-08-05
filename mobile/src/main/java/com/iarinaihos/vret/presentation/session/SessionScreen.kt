package com.iarinaihos.vret.presentation.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.SessionPhase
import com.iarinaihos.vret.domain.model.SessionSummary
import com.iarinaihos.vret.presentation.theme.AlertRed
import com.iarinaihos.vret.presentation.theme.CardShape
import com.iarinaihos.vret.presentation.theme.LightBlue
import com.iarinaihos.vret.presentation.theme.LightBlueSoft
import com.iarinaihos.vret.presentation.theme.Navy
import com.iarinaihos.vret.presentation.theme.NavyElevated
import com.iarinaihos.vret.presentation.theme.NavyLine
import com.iarinaihos.vret.presentation.theme.Orange
import com.iarinaihos.vret.presentation.theme.PillShape

@Composable
fun SessionScreen(viewModel: SessionViewModel) {
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val watchState by viewModel.watchState.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val sample by viewModel.latestSample.collectAsStateWithLifecycle()
    val ppg by viewModel.ppgWaveform.collectAsStateWithLifecycle()
    val watchHr by viewModel.watchHeartRate.collectAsStateWithLifecycle()
    val sensorError by viewModel.sensorError.collectAsStateWithLifecycle()
    val alerts by viewModel.alerts.collectAsStateWithLifecycle()
    val calibrationWaveform by viewModel.calibrationWaveform.collectAsStateWithLifecycle()
    val calibrationRr by viewModel.calibrationRrIntervals.collectAsStateWithLifecycle()
    val summary by viewModel.lastSessionSummary.collectAsStateWithLifecycle()
    val calibrationSeconds by viewModel.calibrationSecondsRemaining.collectAsStateWithLifecycle()

    // Before there is anything to read, the screen is one centred instruction and one button
    // rather than an empty scrolling form. Once a baseline or a report exists, the layout gives
    // way to the detail those need.
    val hasDetail = profile != null || phase.isRunning || (!phase.isRunning && summary != null)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (!hasDetail) {
            OpeningStage(
                phase = phase,
                watchState = watchState,
                sensorError = sensorError,
                calibrationSeconds = calibrationSeconds,
                onCalibrate = viewModel::calibrate
            )
        } else {
            DetailStage(
                phase = phase,
                watchState = watchState,
                sensorError = sensorError,
                calibrationSeconds = calibrationSeconds,
                profile = profile,
                sample = sample,
                ppg = ppg,
                watchHr = watchHr,
                alerts = alerts,
                calibrationWaveform = calibrationWaveform,
                calibrationRr = calibrationRr,
                summary = summary,
                viewModel = viewModel
            )
        }
    }
}

/** Nothing captured yet: title, live status and the single action, centred on the page. */
@Composable
private fun OpeningStage(
    phase: SessionPhase,
    watchState: String,
    sensorError: String?,
    calibrationSeconds: Int,
    onCalibrate: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "VRET monitoring",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Text(
            "Capture a resting baseline before starting an exposure session.",
            style = MaterialTheme.typography.bodyMedium,
            color = LightBlueSoft,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp)
        )

        Spacer(Modifier.height(28.dp))

        StatusPanel(
            phase = phase,
            watchState = watchState,
            calibrationSeconds = calibrationSeconds,
            centred = true
        )

        sensorError?.let {
            Spacer(Modifier.height(16.dp))
            ErrorBanner(it)
        }

        Spacer(Modifier.height(28.dp))

        Button(
            onClick = onCalibrate,
            enabled = phase != SessionPhase.CALIBRATING && !phase.isRunning,
            shape = PillShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = LightBlue,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = NavyElevated,
                disabledContentColor = LightBlueSoft
            ),
            modifier = Modifier
                .widthIn(min = 220.dp)
                .heightIn(min = 56.dp)
        ) {
            Text(
                if (phase == SessionPhase.CALIBRATING) "Calibrating..." else "Begin calibration",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** A baseline, a live session or a report exists, so the detail leads and the controls follow. */
@Composable
private fun DetailStage(
    phase: SessionPhase,
    watchState: String,
    sensorError: String?,
    calibrationSeconds: Int,
    profile: CalibrationProfile?,
    sample: BiometricSample?,
    ppg: List<Int>,
    watchHr: Int?,
    alerts: List<Alert>,
    calibrationWaveform: List<Float>,
    calibrationRr: List<Int>,
    summary: SessionSummary?,
    viewModel: SessionViewModel
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StatusPanel(
            phase = phase,
            watchState = watchState,
            calibrationSeconds = calibrationSeconds,
            centred = false
        )

        sensorError?.let { ErrorBanner(it) }

        Controls(phase = phase, hasBaseline = profile != null, viewModel = viewModel)

        profile?.let { BaselineCard(it, calibrationWaveform, calibrationRr) }

        if (phase.isRunning) {
            LiveSignals(sample = sample, ppg = ppg, watchHr = watchHr)
        }

        if (!phase.isRunning) {
            summary?.let { SessionReport(it) }
        }

        if (alerts.isNotEmpty()) {
            AlertSection(alerts = alerts, onClear = viewModel::clearAlerts)
        }
    }
}

/**
 * What the app is doing right now, in words. The phase name alone tells a therapist nothing
 * about whether to wait, act or intervene, so the sentence is the headline and the state name
 * is the label above it.
 */
@Composable
private fun StatusPanel(
    phase: SessionPhase,
    watchState: String,
    calibrationSeconds: Int,
    centred: Boolean
) {
    val accent = phase.accent()
    val alignment = if (centred) Alignment.CenterHorizontally else Alignment.Start
    val textAlign = if (centred) TextAlign.Center else TextAlign.Start

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = Navy)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = alignment,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (phase == SessionPhase.CALIBRATING || phase == SessionPhase.ACTIVE) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = accent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(color = accent, shape = CircleShape)
                    )
                }
                Text(
                    text = phase.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 10.dp)
                )
            }

            Text(
                text = phase.message(calibrationSeconds),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
                textAlign = textAlign
            )

            Text(
                text = "Watch: $watchState",
                style = MaterialTheme.typography.bodySmall,
                color = LightBlueSoft,
                textAlign = textAlign
            )
        }
    }
}

private fun SessionPhase.accent(): Color = when (this) {
    SessionPhase.IDLE -> LightBlueSoft
    SessionPhase.CALIBRATING -> Orange
    SessionPhase.READY -> LightBlue
    SessionPhase.ACTIVE -> Orange
    SessionPhase.PAUSED -> Orange
    SessionPhase.STOPPED -> LightBlueSoft
    SessionPhase.ERROR -> AlertRed
}

private fun SessionPhase.message(calibrationSeconds: Int): String = when (this) {
    SessionPhase.IDLE -> "Ready when you are. Put the watch on the patient and begin calibration."
    SessionPhase.CALIBRATING ->
        "Capturing the resting baseline - ${calibrationSeconds}s remaining. " +
            "The patient should sit still with their arms resting."
    SessionPhase.READY -> "Baseline captured. Review it below, then start the session."
    SessionPhase.ACTIVE -> "Session running. Live readings are updating below."
    SessionPhase.PAUSED -> "Session paused. Readings are held until you resume."
    SessionPhase.STOPPED -> "Session ended. The report is below."
    SessionPhase.ERROR -> "Something went wrong on the watch."
}

@Composable
private fun ErrorBanner(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(color = AlertRed, shape = CircleShape)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier.padding(start = 12.dp)
            )
        }
    }
}

@Composable
private fun Controls(
    phase: SessionPhase,
    hasBaseline: Boolean,
    viewModel: SessionViewModel
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SecondaryAction(
            label = if (hasBaseline) "Recalibrate" else "Begin calibration",
            enabled = phase != SessionPhase.CALIBRATING && !phase.isRunning,
            onClick = viewModel::calibrate,
            modifier = Modifier.weight(1f)
        )

        when {
            phase == SessionPhase.ACTIVE -> {
                PrimaryAction(
                    label = "Pause",
                    onClick = viewModel::pause,
                    modifier = Modifier.weight(1f)
                )
                AccentAction(
                    label = "Stop",
                    onClick = viewModel::stop,
                    modifier = Modifier.weight(1f)
                )
            }
            phase == SessionPhase.PAUSED -> {
                PrimaryAction(
                    label = "Resume",
                    onClick = viewModel::resume,
                    modifier = Modifier.weight(1f)
                )
                AccentAction(
                    label = "Stop",
                    onClick = viewModel::stop,
                    modifier = Modifier.weight(1f)
                )
            }
            else -> {
                // Starting requires a baseline: every alert threshold is derived from it.
                PrimaryAction(
                    label = "Start session",
                    enabled = hasBaseline && phase.canStartSession,
                    onClick = viewModel::start,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun PrimaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = PillShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = LightBlue,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = NavyElevated,
            disabledContentColor = LightBlueSoft
        ),
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Text(label, fontWeight = FontWeight.Bold)
    }
}

/** Orange, reserved for ending a session - the one control that discards a live recording. */
@Composable
private fun AccentAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        shape = PillShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Orange,
            contentColor = MaterialTheme.colorScheme.onTertiary
        ),
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Text(label, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SecondaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = PillShape,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = LightBlue,
            disabledContentColor = NavyLine
        ),
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Text(label, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = Navy)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = LightBlue,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun BaselineCard(
    profile: CalibrationProfile,
    waveform: List<Float>,
    rrIntervals: List<Int>
) {
    SectionCard("Baseline") {
        Text(
            "${profile.beatCount} beats at ${profile.samplingHz} Hz",
            style = MaterialTheme.typography.bodySmall,
            color = LightBlueSoft
        )
        Metric("Resting HR", "${profile.baselineHr} bpm")
        Metric("RMSSD", "%.1f ms".format(profile.baselineRmssd))
        Metric("Mean RR", "%.1f ms".format(profile.baselineMeanRR))
        Metric("SDNN", "%.1f ms".format(profile.baselineSdnn))
        Metric("pNN50", "%.1f %%".format(profile.baselinePnn50))

        PlotLabel("Waveform")
        // A short excerpt: 30s at full rate is far more points than a phone width can show.
        Waveform(samples = waveform.take(WAVEFORM_EXCERPT), emptyLabel = "No waveform captured")

        PlotLabel("RR intervals")
        SeriesPlot(values = rrIntervals)
    }
}

@Composable
private fun LiveSignals(
    sample: BiometricSample?,
    ppg: List<Int>,
    watchHr: Int?
) {
    SectionCard("Live signals") {
        PlotLabel("PPG (green channel)")
        Waveform(samples = ppg.map { it.toFloat() })

        if (sample == null) {
            Text(
                "Filling the analysis window...",
                style = MaterialTheme.typography.bodyMedium,
                color = Orange
            )
            return@SectionCard
        }

        Metric("HR (from PPG)", "${sample.hr} bpm", highlight = true)
        // Kept alongside as an independent check on the PPG-derived figure.
        Metric("HR (watch sensor)", watchHr?.let { "$it bpm" } ?: "no signal")
        Metric("RMSSD", "%.1f ms".format(sample.rmssd))
        Metric("SDNN", "%.1f ms".format(sample.sdnn))
        Metric("pNN50", "%.1f %%".format(sample.pnn50))
        Metric("Mean RR", "%.1f ms".format(sample.meanRr))
        Metric("Anxiety index", "%.2f".format(sample.anxietyIndex), highlight = true)
        Metric("Beats in window", "${sample.beatCount}")
        Metric("Signal quality", "%.0f %%".format(sample.signalQuality * 100))

        if (!sample.isReliable) {
            Text(
                "Signal too poor to raise alerts from.",
                style = MaterialTheme.typography.bodyMedium,
                color = AlertRed
            )
        }
    }
}

/**
 * The record of the completed session. Data coverage is shown alongside the findings rather
 * than buried, so a conclusion drawn from a poor recording is visibly qualified.
 */
@Composable
private fun SessionReport(summary: SessionSummary) {
    SectionCard("Session report") {
        Metric("Duration", "${summary.durationMs / 1000} s")
        Metric("Peak alert level", summary.peakAlertLevel.name, highlight = true)
        Metric("Alerts raised", "${summary.totalAlerts}")
        Metric("Readings", "${summary.reliableSampleCount} of ${summary.sampleCount} usable")
        Metric("Data coverage", "%.0f %%".format(summary.dataCoverage * 100))
        Metric("Mean signal quality", "%.0f %%".format(summary.meanSignalQuality * 100))

        if (summary.timeInLevelMs.isNotEmpty()) {
            PlotLabel("Time at each level")
            summary.timeInLevelMs.entries
                .sortedBy { it.key.ordinal }
                .forEach { (level, ms) -> Metric(level.name, "${ms / 1000} s") }
        }

        if (summary.metrics.isNotEmpty()) {
            PlotLabel("Worst deviation from baseline")
            summary.metrics.forEach { metric ->
                Metric(
                    metric.metric.displayName,
                    "%.1f (baseline %.1f, %+.0f%%)".format(
                        if (metric.metric.higherIsWorse) metric.maximum else metric.minimum,
                        metric.baseline,
                        metric.worstDeviationPercent
                    )
                )
            }
        }
    }
}

@Composable
private fun AlertSection(alerts: List<Alert>, onClear: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Alerts (${alerts.size})",
                style = MaterialTheme.typography.titleMedium,
                color = Orange,
                fontWeight = FontWeight.Bold
            )
            TextButton(onClick = onClear, shape = PillShape) {
                Text("Clear", color = LightBlue, fontWeight = FontWeight.Bold)
            }
        }
        alerts.forEach { AlertCard(it) }
    }
}

/**
 * Severity is carried by the left edge stripe and the level chip rather than by flooding the
 * card with colour: several alerts can be on screen at once and a wall of red stops separating
 * the one that matters from the rest.
 */
@Composable
private fun AlertCard(alert: Alert) {
    val accent = when (alert.level) {
        AlertLevel.HIGH -> AlertRed
        AlertLevel.ELEVATED -> Orange
        AlertLevel.NONE -> LightBlue
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = Navy)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(width = 1.dp, color = accent.copy(alpha = 0.4f), shape = CardShape)
        ) {
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .heightIn(min = 88.dp)
                    .background(color = accent, shape = StripeShape)
            )
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LevelChip(level = alert.level, accent = accent)
                    Text(
                        alert.metric.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 10.dp)
                    )
                }
                Text(
                    "%.1f now, baseline %.1f (%+.0f%%)".format(
                        alert.value,
                        alert.baseline,
                        alert.percentFromBaseline
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White
                )
                Text(
                    "Options: " + alert.suggestedActions.joinToString { it.displayName },
                    style = MaterialTheme.typography.bodySmall,
                    color = LightBlueSoft
                )
            }
        }
    }
}

@Composable
private fun LevelChip(level: AlertLevel, accent: Color) {
    Box(
        modifier = Modifier
            .background(color = accent.copy(alpha = 0.18f), shape = PillShape)
            .border(width = 1.dp, color = accent, shape = PillShape)
            .padding(horizontal = 10.dp, vertical = 3.dp)
    ) {
        Text(
            level.name,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun PlotLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = LightBlueSoft,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun Metric(label: String, value: String, highlight: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = LightBlueSoft)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = if (highlight) Orange else Color.White,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Rounded on the outer edge only, so the stripe follows the card's own corner. */
private val StripeShape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)

private const val WAVEFORM_EXCERPT = 2_500

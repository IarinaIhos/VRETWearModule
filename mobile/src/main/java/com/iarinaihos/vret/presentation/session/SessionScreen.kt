package com.iarinaihos.vret.presentation.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.SessionPhase
import com.iarinaihos.vret.domain.model.SessionSummary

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(phase.name, style = MaterialTheme.typography.headlineSmall)
            Text("Watch: $watchState", style = MaterialTheme.typography.bodySmall)
        }

        sensorError?.let {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Text(it, modifier = Modifier.padding(12.dp))
            }
        }

        Controls(phase = phase, hasBaseline = profile != null, viewModel = viewModel)

        if (phase == SessionPhase.CALIBRATING) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(
                    "  Capturing resting baseline - ${calibrationSeconds}s remaining. " +
                        "The patient should sit still and rest their arms. " +
                        "No finger on the crown is needed.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        profile?.let { BaselineCard(it, calibrationWaveform, calibrationRr) }

        if (phase.isRunning) {
            LiveSignals(sample = sample, ppg = ppg, watchHr = watchHr)
        }

        if (!phase.isRunning) {
            summary?.let { SessionReport(it) }
        }

        if (alerts.isNotEmpty()) {
            Divider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Alerts", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = { viewModel.clearAlerts() }) { Text("Clear") }
            }
            alerts.forEach { AlertCard(it) }
        }
    }
}

@Composable
private fun Controls(
    phase: SessionPhase,
    hasBaseline: Boolean,
    viewModel: SessionViewModel
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { viewModel.calibrate() },
            enabled = phase != SessionPhase.CALIBRATING && !phase.isRunning
        ) {
            Text(if (hasBaseline) "Recalibrate" else "Begin calibration")
        }

        when {
            phase == SessionPhase.ACTIVE -> {
                Button(onClick = { viewModel.pause() }) { Text("Pause") }
                Button(onClick = { viewModel.stop() }) { Text("Stop") }
            }
            phase == SessionPhase.PAUSED -> {
                Button(onClick = { viewModel.resume() }) { Text("Resume") }
                Button(onClick = { viewModel.stop() }) { Text("Stop") }
            }
            else -> {
                // Starting requires a baseline: every alert threshold is derived from it.
                Button(
                    onClick = { viewModel.start() },
                    enabled = hasBaseline && phase.canStartSession
                ) {
                    Text("Start session")
                }
            }
        }
    }
}

@Composable
private fun BaselineCard(
    profile: CalibrationProfile,
    waveform: List<Float>,
    rrIntervals: List<Int>
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Baseline (from ECG)", style = MaterialTheme.typography.titleMedium)
            Text(
                "${profile.beatCount} beats at ${profile.samplingHz} Hz",
                style = MaterialTheme.typography.bodySmall
            )
            Metric("Resting HR", "${profile.baselineHr} bpm")
            Metric("RMSSD", "%.1f ms".format(profile.baselineRmssd))
            Metric("Mean RR", "%.1f ms".format(profile.baselineMeanRR))
            Metric("SDNN", "%.1f ms".format(profile.baselineSdnn))
            Metric("pNN50", "%.1f %%".format(profile.baselinePnn50))

            Text("ECG waveform", style = MaterialTheme.typography.labelMedium)
            // A short excerpt: 30s at 500 Hz is far more points than a phone width can show.
            Waveform(samples = waveform.take(WAVEFORM_EXCERPT), emptyLabel = "No ECG captured")

            Text("RR intervals", style = MaterialTheme.typography.labelMedium)
            SeriesPlot(values = rrIntervals)
        }
    }
}

@Composable
private fun LiveSignals(
    sample: BiometricSample?,
    ppg: List<Int>,
    watchHr: Int?
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Live signals", style = MaterialTheme.typography.titleMedium)

            Text("PPG (green channel)", style = MaterialTheme.typography.labelMedium)
            Waveform(samples = ppg.map { it.toFloat() })

            if (sample == null) {
                Text(
                    "Filling the analysis window...",
                    style = MaterialTheme.typography.bodySmall
                )
                return@Column
            }

            Metric("HR (from PPG)", "${sample.hr} bpm")
            // Kept alongside as an independent check on the PPG-derived figure.
            Metric("HR (watch sensor)", watchHr?.let { "$it bpm" } ?: "no signal")
            Metric("RMSSD", "%.1f ms".format(sample.rmssd))
            Metric("SDNN", "%.1f ms".format(sample.sdnn))
            Metric("pNN50", "%.1f %%".format(sample.pnn50))
            Metric("Mean RR", "%.1f ms".format(sample.meanRr))
            Metric("Anxiety index", "%.2f".format(sample.anxietyIndex))
            Metric("Beats in window", "${sample.beatCount}")
            Metric("Signal quality", "%.0f %%".format(sample.signalQuality * 100))

            if (!sample.isReliable) {
                Text(
                    "Signal too poor to raise alerts from.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/**
 * The record of the completed session. Data coverage is shown alongside the findings rather
 * than buried, so a conclusion drawn from a poor recording is visibly qualified.
 */
@Composable
private fun SessionReport(summary: SessionSummary) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Session report", style = MaterialTheme.typography.titleMedium)

            Metric("Duration", "${summary.durationMs / 1000} s")
            Metric("Peak alert level", summary.peakAlertLevel.name)
            Metric("Alerts raised", "${summary.totalAlerts}")
            Metric("Readings", "${summary.reliableSampleCount} of ${summary.sampleCount} usable")
            Metric("Data coverage", "%.0f %%".format(summary.dataCoverage * 100))
            Metric("Mean signal quality", "%.0f %%".format(summary.meanSignalQuality * 100))

            if (summary.timeInLevelMs.isNotEmpty()) {
                Text("Time at each level", style = MaterialTheme.typography.labelMedium)
                summary.timeInLevelMs.entries
                    .sortedBy { it.key.ordinal }
                    .forEach { (level, ms) -> Metric(level.name, "${ms / 1000} s") }
            }

            if (summary.metrics.isNotEmpty()) {
                Text(
                    "Worst deviation from baseline",
                    style = MaterialTheme.typography.labelMedium
                )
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
}

@Composable
private fun AlertCard(alert: Alert) {
    val container = when (alert.level) {
        AlertLevel.HIGH -> MaterialTheme.colorScheme.errorContainer
        AlertLevel.ELEVATED -> MaterialTheme.colorScheme.tertiaryContainer
        AlertLevel.NONE -> MaterialTheme.colorScheme.surfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                "${alert.level} - ${alert.metric.displayName}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                "%.1f now, baseline %.1f (%+.0f%%)".format(
                    alert.value,
                    alert.baseline,
                    alert.percentFromBaseline
                ),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Options: " + alert.suggestedActions.joinToString { it.displayName },
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}

private const val WAVEFORM_EXCERPT = 2_500

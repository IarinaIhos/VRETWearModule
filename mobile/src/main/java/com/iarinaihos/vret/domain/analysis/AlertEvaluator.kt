package com.iarinaihos.vret.domain.analysis

import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile

/**
 * Turns each live sample into alerts, against thresholds derived from this patient's ECG
 * baseline.
 *
 * Stateful on purpose. A metric sitting right on its threshold would otherwise raise an alert
 * on every sample, and a therapist who is being interrupted twice a second stops reading the
 * alerts at all - so escalations are reported once, sustained breaches are repeated only
 * occasionally, and recovery has to clear a margin before the alert is released.
 */
class AlertEvaluator(
    private val profile: CalibrationProfile,
    private val thresholds: AlertThresholds = AlertThresholds.fromBaseline(profile),
    /** Margin a metric must recover past before its alert clears, as a fraction. */
    private val hysteresis: Double = 0.10,
    /** How long a sustained breach waits before it is reported again. */
    private val repeatIntervalMs: Long = 30_000L
) {

    private val activeLevel = mutableMapOf<AlertMetric, AlertLevel>()
    private val lastReported = mutableMapOf<AlertMetric, Long>()

    /** Current level per metric, for a live status display. */
    val currentLevels: Map<AlertMetric, AlertLevel> get() = activeLevel.toMap()

    /** The worst level currently active across all metrics. */
    fun overallLevel(): AlertLevel =
        activeLevel.values.maxByOrNull { it.ordinal } ?: AlertLevel.NONE

    fun reset() {
        activeLevel.clear()
        lastReported.clear()
    }

    fun evaluate(sample: BiometricSample): List<Alert> {
        // A window the detector could not trust must not move any alert state; acting on it
        // would mean alerting on sensor dropout rather than on the patient.
        if (!sample.isReliable) return emptyList()

        return AlertMetric.entries.mapNotNull { metric ->
            evaluateMetric(metric, valueOf(metric, sample), sample.timestampMs)
        }
    }

    private fun evaluateMetric(
        metric: AlertMetric,
        value: Double,
        timestampMs: Long
    ): Alert? {
        val baseline = thresholds.baselineFor(metric, profile)

        // A proportional threshold off a zero baseline collapses to zero, which would classify
        // every reading - including one identical to the baseline - as a breach. Patients with
        // very low resting variability calibrate exactly this way, so the metric is skipped
        // rather than allowed to alarm permanently.
        if (metric.scalesWithBaseline && baseline <= 0.0) {
            activeLevel[metric] = AlertLevel.NONE
            return null
        }

        val previous = activeLevel[metric] ?: AlertLevel.NONE
        val raw = thresholds.classify(metric, value)

        val level = when {
            // Escalation is always taken immediately.
            raw.ordinal > previous.ordinal -> raw
            // De-escalation only once the reading has cleared the hysteresis margin, so a
            // metric oscillating around its threshold does not flap.
            raw.ordinal < previous.ordinal && !hasCleared(metric, value, previous) -> previous
            else -> raw
        }

        activeLevel[metric] = level
        if (level == AlertLevel.NONE) {
            lastReported.remove(metric)
            return null
        }

        val escalated = level.ordinal > previous.ordinal
        val dueForRepeat = timestampMs - (lastReported[metric] ?: Long.MIN_VALUE) >= repeatIntervalMs
        if (!escalated && !dueForRepeat) return null

        lastReported[metric] = timestampMs
        return Alert(
            timestampMs = timestampMs,
            metric = metric,
            value = value,
            baseline = baseline,
            threshold = if (level == AlertLevel.HIGH) {
                thresholds.highFor(metric)
            } else {
                thresholds.elevatedFor(metric)
            },
            level = level,
            suggestedActions = Alert.actionsFor(level)
        )
    }

    /** Has the reading recovered past the threshold by the hysteresis margin? */
    private fun hasCleared(metric: AlertMetric, value: Double, level: AlertLevel): Boolean {
        val threshold = if (level == AlertLevel.HIGH) {
            thresholds.highFor(metric)
        } else {
            thresholds.elevatedFor(metric)
        }
        return if (metric.higherIsWorse) {
            value <= threshold * (1 - hysteresis)
        } else {
            value >= threshold * (1 + hysteresis)
        }
    }

    private fun valueOf(metric: AlertMetric, sample: BiometricSample): Double = when (metric) {
        AlertMetric.RMSSD -> sample.rmssd
        AlertMetric.HEART_RATE -> sample.hr.toDouble()
        AlertMetric.PNN50 -> sample.pnn50
        AlertMetric.ANXIETY_INDEX -> sample.anxietyIndex.toDouble()
    }
}

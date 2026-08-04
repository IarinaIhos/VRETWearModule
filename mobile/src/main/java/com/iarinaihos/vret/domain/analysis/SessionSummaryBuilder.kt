package com.iarinaihos.vret.domain.analysis

import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.MetricSummary
import com.iarinaihos.vret.domain.model.SessionSummary

/**
 * Accumulates a session record from the live streams, so the summary is available the moment
 * the session stops rather than requiring the whole session to be replayed.
 *
 * Statistics come only from readings that passed the quality gate: including a window the
 * detector distrusted would let a sensor dropout look like a physiological event in the report.
 * Coverage is reported separately so a poor recording is visible rather than hidden.
 */
class SessionSummaryBuilder(
    private val baseline: CalibrationProfile,
    private val startedAtMs: Long
) {

    private val accumulators = AlertMetric.entries.associateWith { Accumulator() }
    private val alerts = mutableListOf<Alert>()
    private val timeInLevelMs = mutableMapOf<AlertLevel, Long>()

    private var sampleCount = 0
    private var reliableSampleCount = 0
    private var qualitySum = 0.0
    private var peakLevel = AlertLevel.NONE

    private var lastTimestampMs: Long? = null
    private var lastLevel = AlertLevel.NONE

    fun addSample(sample: BiometricSample) {
        sampleCount++
        qualitySum += sample.signalQuality

        // Time is attributed to the level that was in force *until* this reading arrived.
        lastTimestampMs?.let { previous ->
            val elapsed = (sample.timestampMs - previous).coerceAtLeast(0L)
            timeInLevelMs[lastLevel] = (timeInLevelMs[lastLevel] ?: 0L) + elapsed
        }
        lastTimestampMs = sample.timestampMs
        lastLevel = sample.alertLevel

        if (sample.alertLevel.ordinal > peakLevel.ordinal) peakLevel = sample.alertLevel

        if (!sample.isReliable) return
        reliableSampleCount++
        accumulators[AlertMetric.RMSSD]?.add(sample.rmssd)
        accumulators[AlertMetric.HEART_RATE]?.add(sample.hr.toDouble())
        accumulators[AlertMetric.PNN50]?.add(sample.pnn50)
        accumulators[AlertMetric.ANXIETY_INDEX]?.add(sample.anxietyIndex.toDouble())
    }

    fun addAlert(alert: Alert) {
        alerts += alert
    }

    fun build(endedAtMs: Long): SessionSummary = SessionSummary(
        startedAtMs = startedAtMs,
        endedAtMs = endedAtMs,
        baseline = baseline,
        sampleCount = sampleCount,
        reliableSampleCount = reliableSampleCount,
        meanSignalQuality = if (sampleCount == 0) 0f else (qualitySum / sampleCount).toFloat(),
        metrics = buildMetrics(),
        alertsByLevel = alerts.groupingBy { it.level }.eachCount(),
        alertsByMetric = alerts.groupingBy { it.metric }.eachCount(),
        timeInLevelMs = timeInLevelMs.toMap(),
        peakAlertLevel = peakLevel,
        alerts = alerts.toList()
    )

    private fun buildMetrics(): List<MetricSummary> = AlertMetric.entries.mapNotNull { metric ->
        val accumulator = accumulators[metric] ?: return@mapNotNull null
        if (accumulator.isEmpty) return@mapNotNull null

        val baselineValue = baselineFor(metric)
        // The concerning extreme depends on the metric: heart rate rising is bad, HRV falling is.
        val worst = if (metric.higherIsWorse) accumulator.maximum else accumulator.minimum
        val deviation = if (baselineValue > 0.0) {
            (worst - baselineValue) / baselineValue * 100.0
        } else {
            0.0
        }

        MetricSummary(
            metric = metric,
            baseline = baselineValue,
            minimum = accumulator.minimum,
            mean = accumulator.mean,
            maximum = accumulator.maximum,
            worstDeviationPercent = deviation
        )
    }

    private fun baselineFor(metric: AlertMetric): Double = when (metric) {
        AlertMetric.RMSSD -> baseline.baselineRmssd
        AlertMetric.HEART_RATE -> baseline.baselineHr.toDouble()
        AlertMetric.PNN50 -> baseline.baselinePnn50
        // Already expressed as a drop from baseline, so its own baseline is zero by definition.
        AlertMetric.ANXIETY_INDEX -> 0.0
    }

    private class Accumulator {
        private var sum = 0.0
        private var count = 0
        private var min = Double.MAX_VALUE
        private var max = -Double.MAX_VALUE

        val isEmpty: Boolean get() = count == 0
        val minimum: Double get() = if (isEmpty) 0.0 else min
        val maximum: Double get() = if (isEmpty) 0.0 else max
        val mean: Double get() = if (isEmpty) 0.0 else sum / count

        fun add(value: Double) {
            sum += value
            count++
            if (value < min) min = value
            if (value > max) max = value
        }
    }
}

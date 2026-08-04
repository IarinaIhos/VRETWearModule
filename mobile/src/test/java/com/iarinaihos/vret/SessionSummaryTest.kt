package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.SessionSummaryBuilder
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.TherapistAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionSummaryTest {

    private val baseline = CalibrationProfile(
        baselineRmssd = 40.0,
        baselineMeanRR = 800.0,
        baselinePnn50 = 20.0,
        baselineSdnn = 50.0,
        baselineHr = 75,
        beatCount = 37,
        samplingHz = 500,
        timestampMs = 0L
    )

    private fun sample(
        timestampMs: Long,
        hr: Int = 75,
        rmssd: Double = 40.0,
        pnn50: Double = 20.0,
        anxiety: Float = 0f,
        level: AlertLevel = AlertLevel.NONE,
        quality: Float = 1f,
        beats: Int = 30
    ) = BiometricSample(
        timestampMs = timestampMs,
        hr = hr,
        rmssd = rmssd,
        pnn50 = pnn50,
        sdnn = 50.0,
        meanRr = 800.0,
        anxietyIndex = anxiety,
        alertLevel = level,
        signalQuality = quality,
        beatCount = beats
    )

    private fun alert(
        metric: AlertMetric = AlertMetric.RMSSD,
        level: AlertLevel = AlertLevel.ELEVATED,
        timestampMs: Long = 0L
    ) = Alert(
        timestampMs = timestampMs,
        metric = metric,
        value = 24.0,
        baseline = 40.0,
        threshold = 28.0,
        level = level,
        suggestedActions = Alert.actionsFor(level)
    )

    @Test
    fun `duration comes from the session bounds`() {
        val builder = SessionSummaryBuilder(baseline, startedAtMs = 1_000L)
        builder.addSample(sample(2_000L))

        val summary = builder.build(endedAtMs = 61_000L)

        assertEquals(60_000L, summary.durationMs)
        assertEquals(1_000L, summary.startedAtMs)
    }

    @Test
    fun `metric statistics summarise the session`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L, hr = 70, rmssd = 40.0))
        builder.addSample(sample(2_000L, hr = 90, rmssd = 20.0))
        builder.addSample(sample(3_000L, hr = 80, rmssd = 30.0))

        val summary = builder.build(4_000L)
        val hr = summary.summaryFor(AlertMetric.HEART_RATE)!!

        assertEquals(70.0, hr.minimum, 0.001)
        assertEquals(90.0, hr.maximum, 0.001)
        assertEquals(80.0, hr.mean, 0.001)
    }

    @Test
    fun `worst deviation follows the concerning direction of each metric`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L, hr = 90, rmssd = 20.0))
        builder.addSample(sample(2_000L, hr = 75, rmssd = 40.0))

        val summary = builder.build(3_000L)

        // Heart rate is worst at its highest: 90 against a baseline of 75 is +20%.
        val hr = summary.summaryFor(AlertMetric.HEART_RATE)!!
        assertEquals(20.0, hr.worstDeviationPercent, 0.001)

        // RMSSD is worst at its lowest: 20 against a baseline of 40 is -50%.
        val rmssd = summary.summaryFor(AlertMetric.RMSSD)!!
        assertEquals(-50.0, rmssd.worstDeviationPercent, 0.001)
    }

    @Test
    fun `unreliable readings are excluded from the statistics`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L, hr = 75))
        // A sensor dropout must not appear in the report as a physiological event.
        builder.addSample(sample(2_000L, hr = 200, quality = 0.1f, beats = 1))

        val summary = builder.build(3_000L)
        val hr = summary.summaryFor(AlertMetric.HEART_RATE)!!

        assertEquals(75.0, hr.maximum, 0.001)
        assertEquals(2, summary.sampleCount)
        assertEquals(1, summary.reliableSampleCount)
    }

    @Test
    fun `coverage shows how much of the recording was trustworthy`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L))
        builder.addSample(sample(2_000L))
        builder.addSample(sample(3_000L, quality = 0.1f, beats = 1))
        builder.addSample(sample(4_000L, quality = 0.1f, beats = 1))

        val summary = builder.build(5_000L)

        assertEquals(0.5f, summary.dataCoverage, 0.001f)
    }

    @Test
    fun `alerts are counted by level and by metric`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addAlert(alert(AlertMetric.RMSSD, AlertLevel.ELEVATED))
        builder.addAlert(alert(AlertMetric.RMSSD, AlertLevel.HIGH))
        builder.addAlert(alert(AlertMetric.HEART_RATE, AlertLevel.HIGH))

        val summary = builder.build(1_000L)

        assertEquals(3, summary.totalAlerts)
        assertEquals(2, summary.alertsByLevel[AlertLevel.HIGH])
        assertEquals(1, summary.alertsByLevel[AlertLevel.ELEVATED])
        assertEquals(2, summary.alertsByMetric[AlertMetric.RMSSD])
    }

    @Test
    fun `time spent at each alert level is accumulated`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(0L, level = AlertLevel.NONE))
        builder.addSample(sample(10_000L, level = AlertLevel.ELEVATED))
        builder.addSample(sample(15_000L, level = AlertLevel.HIGH))
        builder.addSample(sample(20_000L, level = AlertLevel.NONE))

        val summary = builder.build(20_000L)

        // Each interval is credited to the level in force before the next reading arrived.
        assertEquals(10_000L, summary.timeInLevelMs[AlertLevel.NONE])
        assertEquals(5_000L, summary.timeInLevelMs[AlertLevel.ELEVATED])
        assertEquals(5_000L, summary.timeInLevelMs[AlertLevel.HIGH])
    }

    @Test
    fun `peak level records the worst point of the session`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L, level = AlertLevel.ELEVATED))
        builder.addSample(sample(2_000L, level = AlertLevel.HIGH))
        builder.addSample(sample(3_000L, level = AlertLevel.NONE))

        // Recovery must not erase that the session reached HIGH.
        assertEquals(AlertLevel.HIGH, builder.build(4_000L).peakAlertLevel)
    }

    @Test
    fun `the baseline the session was judged against is retained`() {
        val summary = SessionSummaryBuilder(baseline, 0L).build(1_000L)

        // Without this the report's percentages could not be reinterpreted later.
        assertEquals(40.0, summary.baseline.baselineRmssd, 0.001)
        assertEquals(75, summary.baseline.baselineHr)
    }

    @Test
    fun `suggested actions survive into the record`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addAlert(alert(level = AlertLevel.HIGH))

        val stored = builder.build(1_000L).alerts.first()

        assertEquals(TherapistAction.STOP_SESSION, stored.suggestedActions.first())
    }

    @Test
    fun `a session with no readings summarises without failing`() {
        // Stopping immediately after starting must not produce a crash or bogus figures.
        val summary = SessionSummaryBuilder(baseline, 0L).build(1_000L)

        assertEquals(0, summary.sampleCount)
        assertEquals(0f, summary.dataCoverage, 0.001f)
        assertEquals(AlertLevel.NONE, summary.peakAlertLevel)
        assertTrue(summary.metrics.isEmpty())
        assertNull(summary.summaryFor(AlertMetric.RMSSD))
    }

    @Test
    fun `mean signal quality covers every reading including poor ones`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L, quality = 1.0f))
        builder.addSample(sample(2_000L, quality = 0.0f, beats = 1))

        // Quality is about the recording, so unreliable readings still count toward it.
        assertEquals(0.5f, builder.build(3_000L).meanSignalQuality, 0.001f)
    }

    @Test
    fun `the anxiety index is summarised despite having no baseline`() {
        val builder = SessionSummaryBuilder(baseline, 0L)
        builder.addSample(sample(1_000L, anxiety = 0.2f))
        builder.addSample(sample(2_000L, anxiety = 0.7f))

        val anxiety = builder.build(3_000L).summaryFor(AlertMetric.ANXIETY_INDEX)
        assertNotNull(anxiety)
        assertEquals(0.7, anxiety!!.maximum, 0.001)
        // Its baseline is zero by definition, so no percentage deviation is reported.
        assertEquals(0.0, anxiety.worstDeviationPercent, 0.001)
    }
}

package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.AlertEvaluator
import com.iarinaihos.vret.domain.analysis.AlertThresholds
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.TherapistAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertEvaluatorTest {

    /** Baseline RMSSD 40 ms, resting HR 75 bpm - a plausible calibration result. */
    private fun profile(
        rmssd: Double = 40.0,
        hr: Int = 75,
        pnn50: Double = 20.0
    ) = CalibrationProfile(
        baselineRmssd = rmssd,
        baselineMeanRR = 800.0,
        baselinePnn50 = pnn50,
        baselineSdnn = 50.0,
        baselineHr = hr,
        beatCount = 37,
        samplingHz = 500,
        timestampMs = 0L
    )

    private fun sample(
        timestampMs: Long = 0L,
        hr: Int = 75,
        rmssd: Double = 40.0,
        pnn50: Double = 20.0,
        anxiety: Float = 0f,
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
        alertLevel = AlertLevel.NONE,
        signalQuality = quality,
        beatCount = beats
    )

    // ---------- thresholds derive from the baseline ----------

    @Test
    fun `thresholds are proportional to the calibrated baseline`() {
        val thresholds = AlertThresholds.fromBaseline(profile(rmssd = 40.0, hr = 75))

        // 30% and 50% below a baseline of 40 ms.
        assertEquals(28.0, thresholds.rmssdElevated, 0.001)
        assertEquals(20.0, thresholds.rmssdHigh, 0.001)
        // 15% and 30% above a resting 75 bpm.
        assertEquals(86.25, thresholds.heartRateElevated, 0.001)
        assertEquals(97.5, thresholds.heartRateHigh, 0.001)
    }

    @Test
    fun `two patients get different absolute thresholds from the same rules`() {
        // The clinical justification for calibrating per session.
        val athlete = AlertThresholds.fromBaseline(profile(rmssd = 80.0, hr = 50))
        val sedentary = AlertThresholds.fromBaseline(profile(rmssd = 25.0, hr = 85))

        assertEquals(56.0, athlete.rmssdElevated, 0.001)
        assertEquals(17.5, sedentary.rmssdElevated, 0.001)
        // The same 30 ms reading is a 62% collapse for the athlete and entirely normal for the
        // sedentary patient. A fixed threshold could not tell these two situations apart.
        assertEquals(AlertLevel.HIGH, athlete.classify(AlertMetric.RMSSD, 30.0))
        assertEquals(AlertLevel.NONE, sedentary.classify(AlertMetric.RMSSD, 30.0))
        // And just past the athlete's elevated line, but still short of high.
        assertEquals(AlertLevel.ELEVATED, athlete.classify(AlertMetric.RMSSD, 50.0))
    }

    @Test
    fun `falling metrics and rising metrics breach in opposite directions`() {
        val thresholds = AlertThresholds.fromBaseline(profile())

        // RMSSD is concerning when it falls.
        assertEquals(AlertLevel.HIGH, thresholds.classify(AlertMetric.RMSSD, 15.0))
        assertEquals(AlertLevel.NONE, thresholds.classify(AlertMetric.RMSSD, 45.0))
        // Heart rate is concerning when it rises.
        assertEquals(AlertLevel.HIGH, thresholds.classify(AlertMetric.HEART_RATE, 100.0))
        assertEquals(AlertLevel.NONE, thresholds.classify(AlertMetric.HEART_RATE, 70.0))
    }

    // ---------- alert emission ----------

    @Test
    fun `a calm sample raises nothing`() {
        val evaluator = AlertEvaluator(profile())
        assertTrue(evaluator.evaluate(sample()).isEmpty())
        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
    }

    @Test
    fun `a breach names the metric, the reading and the baseline`() {
        val evaluator = AlertEvaluator(profile(rmssd = 40.0))

        // 40% below the 40 ms baseline: past elevated, short of high.
        val alerts = evaluator.evaluate(sample(rmssd = 24.0))

        val rmssd = alerts.firstOrNull { it.metric == AlertMetric.RMSSD }
        assertNotNull("Expected an RMSSD alert", rmssd)
        assertEquals(AlertLevel.ELEVATED, rmssd!!.level)
        assertEquals(24.0, rmssd.value, 0.001)
        assertEquals(40.0, rmssd.baseline, 0.001)
        assertEquals("RMSSD", rmssd.metric.displayName)
        assertEquals(-40.0, rmssd.percentFromBaseline, 0.001)
    }

    @Test
    fun `a breach offers the therapist concrete actions`() {
        val evaluator = AlertEvaluator(profile())

        val elevated = evaluator.evaluate(sample(rmssd = 24.0))
            .first { it.metric == AlertMetric.RMSSD }
        assertEquals(
            listOf(TherapistAction.DECREASE_INTENSITY, TherapistAction.PAUSE_SESSION),
            elevated.suggestedActions
        )

        // Escalating puts stopping the session in front of the therapist first.
        val high = evaluator.evaluate(sample(timestampMs = 1_000, rmssd = 15.0))
            .first { it.metric == AlertMetric.RMSSD }
        assertEquals(AlertLevel.HIGH, high.level)
        assertEquals(TherapistAction.STOP_SESSION, high.suggestedActions.first())
    }

    @Test
    fun `several metrics can breach at once`() {
        val evaluator = AlertEvaluator(profile())

        val alerts = evaluator.evaluate(
            sample(hr = 100, rmssd = 15.0, pnn50 = 5.0, anxiety = 0.6f)
        )

        assertEquals(4, alerts.size)
        assertEquals(AlertLevel.HIGH, evaluator.overallLevel())
    }

    // ---------- hysteresis ----------

    @Test
    fun `a sustained breach is not repeated on every sample`() {
        val evaluator = AlertEvaluator(profile())

        val first = evaluator.evaluate(sample(timestampMs = 0, rmssd = 24.0))
        assertTrue(first.any { it.metric == AlertMetric.RMSSD })

        // Same level a second later: the therapist has already been told.
        val second = evaluator.evaluate(sample(timestampMs = 1_000, rmssd = 24.0))
        assertTrue(second.none { it.metric == AlertMetric.RMSSD })
    }

    @Test
    fun `a sustained breach is repeated after the repeat interval`() {
        val evaluator = AlertEvaluator(profile(), repeatIntervalMs = 30_000L)

        evaluator.evaluate(sample(timestampMs = 0, rmssd = 24.0))
        val later = evaluator.evaluate(sample(timestampMs = 30_000, rmssd = 24.0))

        assertTrue("Still breaching after 30s should be re-reported", later.any {
            it.metric == AlertMetric.RMSSD
        })
    }

    @Test
    fun `a metric hovering on its threshold does not flap`() {
        val evaluator = AlertEvaluator(profile())
        // Elevated threshold is 28.0.
        evaluator.evaluate(sample(timestampMs = 0, rmssd = 27.9))
        assertEquals(AlertLevel.ELEVATED, evaluator.currentLevels[AlertMetric.RMSSD])

        // Barely above the threshold - not a real recovery, so the alert holds.
        evaluator.evaluate(sample(timestampMs = 1_000, rmssd = 28.5))
        assertEquals(AlertLevel.ELEVATED, evaluator.currentLevels[AlertMetric.RMSSD])
    }

    @Test
    fun `an alert clears once the metric genuinely recovers`() {
        val evaluator = AlertEvaluator(profile())
        evaluator.evaluate(sample(timestampMs = 0, rmssd = 24.0))
        assertEquals(AlertLevel.ELEVATED, evaluator.currentLevels[AlertMetric.RMSSD])

        // Well clear of the 28.0 threshold plus the 10% margin.
        evaluator.evaluate(sample(timestampMs = 2_000, rmssd = 38.0))
        assertEquals(AlertLevel.NONE, evaluator.currentLevels[AlertMetric.RMSSD])
    }

    @Test
    fun `escalation is reported immediately even mid-interval`() {
        val evaluator = AlertEvaluator(profile(), repeatIntervalMs = 30_000L)

        evaluator.evaluate(sample(timestampMs = 0, rmssd = 24.0))
        // Deteriorating must not wait for the repeat interval.
        val worse = evaluator.evaluate(sample(timestampMs = 500, rmssd = 15.0))

        val alert = worse.firstOrNull { it.metric == AlertMetric.RMSSD }
        assertNotNull("Escalation must not be suppressed", alert)
        assertEquals(AlertLevel.HIGH, alert!!.level)
    }

    // ---------- signal quality gating ----------

    @Test
    fun `an unreliable window raises nothing`() {
        val evaluator = AlertEvaluator(profile())

        // Numbers that would breach every threshold, but from a window the detector distrusts.
        val alerts = evaluator.evaluate(
            sample(hr = 120, rmssd = 5.0, anxiety = 0.9f, quality = 0.2f, beats = 2)
        )

        assertTrue("Sensor dropout must not look like a panic attack", alerts.isEmpty())
    }

    @Test
    fun `too few beats makes a window unreliable regardless of quality`() {
        val evaluator = AlertEvaluator(profile())

        val alerts = evaluator.evaluate(sample(rmssd = 5.0, quality = 1f, beats = 3))

        assertTrue(alerts.isEmpty())
    }

    // ---------- degenerate baselines ----------

    @Test
    fun `a metric that calibrates to zero never alerts`() {
        // A very low-variability patient calibrates with pNN50 at zero. Thresholds are a
        // proportion of the baseline, so they collapse to zero too, and an unchanged reading
        // of 0.0 would otherwise classify as HIGH and alarm for the whole session.
        val evaluator = AlertEvaluator(profile(pnn50 = 0.0))

        val alerts = evaluator.evaluate(sample(pnn50 = 0.0))

        assertTrue(
            "An unchanged metric must not raise an alert",
            alerts.none { it.metric == AlertMetric.PNN50 }
        )
        assertEquals(AlertLevel.NONE, evaluator.currentLevels[AlertMetric.PNN50])
    }

    @Test
    fun `a zero baseline on one metric does not suppress the others`() {
        val evaluator = AlertEvaluator(profile(rmssd = 40.0, pnn50 = 0.0))

        val alerts = evaluator.evaluate(sample(rmssd = 15.0, pnn50 = 0.0))

        assertTrue(alerts.none { it.metric == AlertMetric.PNN50 })
        assertTrue("RMSSD must still be evaluated", alerts.any { it.metric == AlertMetric.RMSSD })
    }

    @Test
    fun `the anxiety index still works with a zero baseline`() {
        // It is defined as a fractional drop, so its thresholds are absolute rather than
        // proportional and a zero baseline is expected, not degenerate.
        val evaluator = AlertEvaluator(profile())

        val alerts = evaluator.evaluate(sample(anxiety = 0.6f))

        val anxiety = alerts.firstOrNull { it.metric == AlertMetric.ANXIETY_INDEX }
        assertNotNull("Anxiety index must still alert", anxiety)
        assertEquals(AlertLevel.HIGH, anxiety!!.level)
    }

    @Test
    fun `reset clears alert state between sessions`() {
        val evaluator = AlertEvaluator(profile())
        evaluator.evaluate(sample(rmssd = 15.0))
        assertEquals(AlertLevel.HIGH, evaluator.overallLevel())

        evaluator.reset()

        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
    }
}

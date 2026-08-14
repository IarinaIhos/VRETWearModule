package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.AlertEvaluator
import com.iarinaihos.vret.domain.analysis.AlertThresholds
import com.iarinaihos.vret.domain.analysis.MotionConfig
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.TherapistAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fused anxiety index is the sole alert trigger, so these exercise it and the two gates
 * around it: HRV confidence, which decides whether a reading may be attributed to anxiety at
 * all, and persistence, which decides whether a change is sustained.
 */
class AlertEvaluatorTest {

    private val config = MotionConfig()

    /** Above the confidence gate, so evaluation proceeds normally. */
    private val trusted = 1.0

    /** Below it, so the window cannot raise or clear anything. */
    private val untrusted = 0.0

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
        anxiety: Float = 0f,
        hr: Int = 75,
        rmssd: Double = 40.0,
        quality: Float = 1f,
        beats: Int = 30
    ) = BiometricSample(
        timestampMs = timestampMs,
        hr = hr,
        rmssd = rmssd,
        pnn50 = 20.0,
        sdnn = 50.0,
        meanRr = 800.0,
        anxietyIndex = anxiety,
        alertLevel = AlertLevel.NONE,
        signalQuality = quality,
        beatCount = beats
    )

    /** Feeds enough breaching windows to satisfy persistence, returning the alerts raised. */
    private fun drive(
        evaluator: AlertEvaluator,
        anxiety: Float,
        confidence: Double = trusted,
        windows: Int = MotionConfig.ALERT_PERSIST_M,
        startMs: Long = 0L
    ) = (0 until windows).flatMap { i ->
        evaluator.evaluate(sample(timestampMs = startMs + i * 1_000L, anxiety = anxiety), confidence)
    }

    // ---------- thresholds still derive from the baseline ----------

    @Test
    fun `thresholds are proportional to the calibrated baseline`() {
        val thresholds = AlertThresholds.fromBaseline(profile(rmssd = 40.0, hr = 75))

        assertEquals(28.0, thresholds.rmssdElevated, 0.001)
        assertEquals(20.0, thresholds.rmssdHigh, 0.001)
        assertEquals(86.25, thresholds.heartRateElevated, 0.001)
        assertEquals(97.5, thresholds.heartRateHigh, 0.001)
    }

    @Test
    fun `two patients get different absolute thresholds from the same rules`() {
        val athlete = AlertThresholds.fromBaseline(profile(rmssd = 80.0, hr = 50))
        val sedentary = AlertThresholds.fromBaseline(profile(rmssd = 25.0, hr = 85))

        assertEquals(AlertLevel.HIGH, athlete.classify(AlertMetric.RMSSD, 30.0))
        assertEquals(AlertLevel.NONE, sedentary.classify(AlertMetric.RMSSD, 30.0))
    }

    // ---------- the anxiety index is the only trigger ----------

    @Test
    fun `a calm sample raises nothing`() {
        val evaluator = AlertEvaluator(profile())
        assertTrue(evaluator.evaluate(sample(), trusted).isEmpty())
        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
    }

    @Test
    fun `raw metrics no longer alert on their own`() {
        val evaluator = AlertEvaluator(profile())

        // Heart rate far past its HIGH threshold and RMSSD collapsed - but the fused index says
        // calm, which is exactly the exertion case: the readings are real, the attribution is
        // not available.
        val alerts = drive(evaluator, anxiety = 0f, windows = 5).plus(
            evaluator.evaluate(
                sample(timestampMs = 6_000, hr = 140, rmssd = 5.0, anxiety = 0f),
                trusted
            )
        )

        assertTrue("Only the fused index may alert", alerts.isEmpty())
        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
    }

    @Test
    fun `a sustained breach of the fused index raises an alert`() {
        val evaluator = AlertEvaluator(profile())

        val alerts = drive(evaluator, anxiety = 0.6f)

        val alert = alerts.firstOrNull()
        assertNotNull("A sustained breach must alert", alert)
        assertEquals(AlertMetric.ANXIETY_INDEX, alert!!.metric)
        assertEquals(AlertLevel.HIGH, alert.level)
        assertFalse("A measured alert is not held", alert.held)
        assertEquals(TherapistAction.STOP_SESSION, alert.suggestedActions.first())
    }

    // ---------- persistence ----------

    @Test
    fun `a single breaching window does not alert`() {
        val evaluator = AlertEvaluator(profile())

        val alerts = evaluator.evaluate(sample(anxiety = 0.6f), trusted)

        assertTrue("One window is a blip, not a trend", alerts.isEmpty())
        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
    }

    @Test
    fun `a breach fires once it has persisted`() {
        val evaluator = AlertEvaluator(profile())

        // M-1 windows raise nothing; the Mth does.
        repeat(MotionConfig.ALERT_PERSIST_M - 1) { i ->
            assertTrue(
                evaluator.evaluate(sample(timestampMs = i * 1_000L, anxiety = 0.6f), trusted)
                    .isEmpty()
            )
        }
        val firing = evaluator.evaluate(
            sample(timestampMs = MotionConfig.ALERT_PERSIST_M * 1_000L, anxiety = 0.6f),
            trusted
        )

        assertEquals(1, firing.size)
    }

    // ---------- confidence gating ----------

    @Test
    fun `a low-confidence window cannot raise an alert`() {
        val evaluator = AlertEvaluator(profile())

        val alerts = drive(evaluator, anxiety = 0.9f, confidence = untrusted, windows = 10)

        assertTrue("Movement must not manufacture an alert", alerts.isEmpty())
        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
    }

    @Test
    fun `a low-confidence window cannot clear an active alert`() {
        val evaluator = AlertEvaluator(profile())
        drive(evaluator, anxiety = 0.6f)
        assertEquals(AlertLevel.HIGH, evaluator.overallLevel())

        // A calm-looking reading, but from a window that cannot be attributed. A spike that
        // began before the patient moved must not be erased by the movement.
        evaluator.evaluate(sample(timestampMs = 5_000, anxiety = 0f), untrusted)

        assertEquals(AlertLevel.HIGH, evaluator.overallLevel())
        assertTrue(evaluator.isHolding)
    }

    @Test
    fun `evaluation resumes once confidence recovers`() {
        val evaluator = AlertEvaluator(profile())
        drive(evaluator, anxiety = 0.6f)
        evaluator.evaluate(sample(timestampMs = 5_000, anxiety = 0f), untrusted)
        assertTrue(evaluator.isHolding)

        // Genuinely recovered, and now trustworthy.
        evaluator.evaluate(sample(timestampMs = 6_000, anxiety = 0f), trusted)

        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
        assertFalse(evaluator.isHolding)
    }

    @Test
    fun `a held alert is downgraded one level once the hold times out`() {
        val evaluator = AlertEvaluator(profile())
        drive(evaluator, anxiety = 0.6f)
        assertEquals(AlertLevel.HIGH, evaluator.overallLevel())

        // Start the hold, then run past the bound.
        evaluator.evaluate(sample(timestampMs = 10_000, anxiety = 0f), untrusted)
        val onTimeout = evaluator.evaluate(
            sample(timestampMs = 10_000 + MotionConfig.ALERT_MAX_HOLD_MS, anxiety = 0f),
            untrusted
        )

        assertEquals("One level, not straight to nothing", AlertLevel.ELEVATED, evaluator.overallLevel())
        assertEquals(1, onTimeout.size)
        assertTrue("A held report must be marked as such", onTimeout.first().held)
    }

    @Test
    fun `a held alert is repeated and marked held`() {
        val evaluator = AlertEvaluator(profile(), repeatIntervalMs = 5_000L)
        drive(evaluator, anxiety = 0.6f)

        val repeat = evaluator.evaluate(sample(timestampMs = 20_000, anxiety = 0f), untrusted)

        assertEquals(1, repeat.size)
        assertTrue(repeat.first().held)
        assertEquals(AlertLevel.HIGH, repeat.first().level)
    }

    // ---------- hysteresis and repeats ----------

    @Test
    fun `a sustained breach is not repeated on every window`() {
        val evaluator = AlertEvaluator(profile(), repeatIntervalMs = 30_000L)
        drive(evaluator, anxiety = 0.6f)

        val next = evaluator.evaluate(sample(timestampMs = 4_000, anxiety = 0.6f), trusted)

        assertTrue(next.isEmpty())
    }

    @Test
    fun `a sustained breach is repeated after the repeat interval`() {
        val evaluator = AlertEvaluator(profile(), repeatIntervalMs = 30_000L)
        drive(evaluator, anxiety = 0.6f)

        val later = evaluator.evaluate(sample(timestampMs = 40_000, anxiety = 0.6f), trusted)

        assertEquals(1, later.size)
        assertFalse(later.first().held)
    }

    @Test
    fun `an index hovering on its threshold does not flap`() {
        val evaluator = AlertEvaluator(profile())
        // ELEVATED at 0.30, HIGH at 0.50.
        drive(evaluator, anxiety = 0.31f)
        assertEquals(AlertLevel.ELEVATED, evaluator.currentLevel)

        // Barely below the threshold is not a recovery.
        evaluator.evaluate(sample(timestampMs = 5_000, anxiety = 0.29f), trusted)

        assertEquals(AlertLevel.ELEVATED, evaluator.currentLevel)
    }

    @Test
    fun `an alert clears once the index genuinely recovers`() {
        val evaluator = AlertEvaluator(profile())
        drive(evaluator, anxiety = 0.31f)
        assertEquals(AlertLevel.ELEVATED, evaluator.currentLevel)

        // Well clear of 0.30 less the 10% margin.
        evaluator.evaluate(sample(timestampMs = 5_000, anxiety = 0.1f), trusted)

        assertEquals(AlertLevel.NONE, evaluator.currentLevel)
    }

    // ---------- reliability ----------

    @Test
    fun `an unreliable window raises nothing`() {
        val evaluator = AlertEvaluator(profile())

        val alerts = drive(evaluator, anxiety = 0.9f, windows = 10).plus(
            evaluator.evaluate(
                sample(timestampMs = 20_000, anxiety = 0.9f, quality = 0.2f, beats = 2),
                trusted
            )
        )

        // The persisting windows above were reliable, so the first alert stands; what matters
        // is that the unreliable window itself contributed nothing new.
        assertTrue(alerts.none { it.timestampMs == 20_000L })
    }

    @Test
    fun `reset clears alert state between sessions`() {
        val evaluator = AlertEvaluator(profile())
        drive(evaluator, anxiety = 0.6f)
        assertEquals(AlertLevel.HIGH, evaluator.overallLevel())

        evaluator.reset()

        assertEquals(AlertLevel.NONE, evaluator.overallLevel())
        assertFalse(evaluator.isHolding)
    }
}

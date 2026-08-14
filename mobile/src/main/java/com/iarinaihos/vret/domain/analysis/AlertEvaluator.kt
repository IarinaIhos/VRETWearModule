package com.iarinaihos.vret.domain.analysis

import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.AlertMetric
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile

/**
 * Decides when the therapist is interrupted.
 *
 * **One trigger.** The fused, motion-weighted, smoothed anxiety index is the only thing that can
 * raise an alert. RMSSD, heart rate and pNN50 remain on the chart and in the report, but they no
 * longer threshold independently.
 *
 * The reason is attribution, not measurement. Waving an arm raises heart rate genuinely — the
 * reading is correct — and a raw HR threshold fired on exactly that during testing: twelve
 * alerts, peak HIGH, from a patient who was calm and moving. Motion weighting cannot fix it,
 * because `w_hr` stays high through movement by design; heart rate really does survive motion.
 * What it cannot do is separate exertion from anxiety. Only the HRV terms can, and those are
 * precisely what motion destroys. So the fused index, which already carries that weighting,
 * decides — and nothing alerts around it.
 *
 * **Confidence gates raising, never clearing.** An alert may only be raised or escalated when
 * the *HRV* weight is trustworthy. Gating on `w_hr` would be pointless for the same reason it
 * cannot attribute. But a low-confidence window is not evidence of recovery either, so it may
 * not clear or downgrade an alert that is already active: a spike that began before the patient
 * moved must not be erased by the movement. It is held instead, and bounded, so a stale alert
 * cannot outlive its evidence indefinitely.
 *
 * **Confidence and persistence are separate concerns**, deliberately kept apart in the code
 * below. Confidence answers "can this reading be attributed to anxiety at all?"; persistence
 * answers "is this a sustained change or a single-window blip?". Conflating them into one
 * threshold would make each harder to reason about and to tune.
 *
 * Taken with the interval-timing factor in [MotionConfidence], the rest-corruption case is
 * covered from both sides: a notch-corrupted window has `w_hrv` driven to zero by the ratio
 * term, so it can neither manufacture an alert nor be trusted to clear a real one.
 */
class AlertEvaluator(
    private val profile: CalibrationProfile,
    private val thresholds: AlertThresholds = AlertThresholds.fromBaseline(profile),
    private val config: MotionConfig = MotionConfig(),
    /** Margin the index must recover past before its alert clears, as a fraction. */
    private val hysteresis: Double = 0.10,
    /** How long a sustained breach waits before it is reported again. */
    private val repeatIntervalMs: Long = 30_000L
) {

    private var activeLevel = AlertLevel.NONE
    private var lastReportedMs: Long? = null
    private var holdStartedMs: Long? = null

    /** The last [MotionConfig.alertPersistN] classifications, oldest first. */
    private val recent = ArrayDeque<AlertLevel>()

    /** The level currently in force, for the live display and for stamping on each sample. */
    val currentLevel: AlertLevel get() = activeLevel

    fun overallLevel(): AlertLevel = activeLevel

    /** True while an alert is being carried through a stretch of untrustworthy windows. */
    val isHolding: Boolean get() = holdStartedMs != null && activeLevel != AlertLevel.NONE

    fun reset() {
        activeLevel = AlertLevel.NONE
        lastReportedMs = null
        holdStartedMs = null
        recent.clear()
    }

    /**
     * @param hrvConfidence the window's `w_hrv`. Not `confidence`, which is the maximum of the
     *   two weights and stays high on heart rate alone.
     */
    fun evaluate(sample: BiometricSample, hrvConfidence: Double): List<Alert> {
        // Unchanged: a window the detector could not read says nothing about the patient, and
        // must not move alert state in either direction.
        if (!sample.isReliable) return emptyList()

        val value = sample.anxietyIndex.toDouble()
        val observed = thresholds.classify(AlertMetric.ANXIETY_INDEX, value)

        recent.addLast(observed)
        while (recent.size > config.alertPersistN) recent.removeFirst()

        if (hrvConfidence < config.wHrvAlertMin) return holdThrough(sample.timestampMs, value)
        holdStartedMs = null

        val previous = activeLevel
        activeLevel = when {
            // Escalation waits for persistence, so one aberrant window cannot interrupt.
            observed.ordinal > previous.ordinal ->
                if (hasPersisted(observed)) observed else previous
            // De-escalation waits for the hysteresis margin, so a value sitting on its
            // threshold does not flap.
            observed.ordinal < previous.ordinal ->
                if (hasCleared(value, previous)) observed else previous
            else -> observed
        }

        if (activeLevel == AlertLevel.NONE) {
            lastReportedMs = null
            return emptyList()
        }

        val escalated = activeLevel.ordinal > previous.ordinal
        val dueForRepeat = isDueForRepeat(sample.timestampMs)
        if (!escalated && !dueForRepeat) return emptyList()

        lastReportedMs = sample.timestampMs
        return listOf(alertAt(sample.timestampMs, value, activeLevel, held = false))
    }

    /**
     * Carries an existing alert through windows that cannot be attributed.
     *
     * Raises nothing — there is no trustworthy evidence to raise on — and clears nothing, for
     * the same reason. Repeats are still emitted so a therapist watching does not conclude the
     * alert has gone away, and they are marked so the record distinguishes a held report from a
     * measured one.
     */
    private fun holdThrough(timestampMs: Long, value: Double): List<Alert> {
        if (activeLevel == AlertLevel.NONE) return emptyList()

        val startedAt = holdStartedMs ?: timestampMs.also { holdStartedMs = it }

        if (timestampMs - startedAt >= config.alertMaxHoldMs) {
            // One level, not straight to nothing: the evidence has aged out, but an alert that
            // was HIGH a minute ago is not thereby absent.
            activeLevel = AlertLevel.entries[(activeLevel.ordinal - 1).coerceAtLeast(0)]
            holdStartedMs = timestampMs
            lastReportedMs = timestampMs
            if (activeLevel == AlertLevel.NONE) return emptyList()
            return listOf(alertAt(timestampMs, value, activeLevel, held = true))
        }

        if (!isDueForRepeat(timestampMs)) return emptyList()
        lastReportedMs = timestampMs
        return listOf(alertAt(timestampMs, value, activeLevel, held = true))
    }

    private fun hasPersisted(level: AlertLevel): Boolean =
        recent.count { it.ordinal >= level.ordinal } >= config.alertPersistM

    private fun isDueForRepeat(timestampMs: Long): Boolean =
        timestampMs - (lastReportedMs ?: Long.MIN_VALUE) >= repeatIntervalMs

    /** Has the index recovered past its threshold by the hysteresis margin? */
    private fun hasCleared(value: Double, level: AlertLevel): Boolean {
        val threshold = thresholdFor(level)
        // The anxiety index rises under stress, so recovery is a fall.
        return value <= threshold * (1 - hysteresis)
    }

    private fun thresholdFor(level: AlertLevel): Double =
        if (level == AlertLevel.HIGH) {
            thresholds.highFor(AlertMetric.ANXIETY_INDEX)
        } else {
            thresholds.elevatedFor(AlertMetric.ANXIETY_INDEX)
        }

    private fun alertAt(
        timestampMs: Long,
        value: Double,
        level: AlertLevel,
        held: Boolean
    ) = Alert(
        timestampMs = timestampMs,
        metric = AlertMetric.ANXIETY_INDEX,
        value = value,
        // The index is already expressed as a movement away from rest, so its own baseline is
        // zero by definition.
        baseline = thresholds.baselineFor(AlertMetric.ANXIETY_INDEX, profile),
        threshold = thresholdFor(level),
        level = level,
        suggestedActions = Alert.actionsFor(level),
        held = held
    )
}

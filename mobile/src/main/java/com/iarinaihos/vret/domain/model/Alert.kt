package com.iarinaihos.vret.domain.model

/**
 * A metric that can breach its baseline-derived threshold during a session.
 *
 * @param higherIsWorse HRV measures fall under stress while heart rate rises, so the direction
 *   of a breach differs per metric and has to be carried with it.
 * @param scalesWithBaseline whether the thresholds are a proportion of the calibrated value.
 *   Such a metric is meaningless when its baseline calibrates to zero - a proportion of zero
 *   is zero, so every reading including an unchanged one would breach. The anxiety index is
 *   exempt because it is already expressed as a fractional drop, with absolute cut-offs.
 */
enum class AlertMetric(
    val displayName: String,
    val higherIsWorse: Boolean,
    val scalesWithBaseline: Boolean = true
) {
    RMSSD("RMSSD", higherIsWorse = false),
    HEART_RATE("Heart rate", higherIsWorse = true),
    PNN50("pNN50", higherIsWorse = false),
    ANXIETY_INDEX("Anxiety index", higherIsWorse = true, scalesWithBaseline = false)
}

/** What the therapist can do about a breach. The desktop renders these as buttons. */
enum class TherapistAction(val displayName: String) {
    DECREASE_INTENSITY("Decrease VR intensity"),
    PAUSE_SESSION("Pause session"),
    STOP_SESSION("Stop session")
}

/**
 * Carries everything the therapist needs to decide: which metric moved, what it reads now,
 * what this patient's own baseline was, and what can be done about it.
 */
data class Alert(
    val timestampMs: Long,
    val metric: AlertMetric,
    val value: Double,
    val baseline: Double,
    val threshold: Double,
    val level: AlertLevel,
    val suggestedActions: List<TherapistAction>,
    /**
     * True when this report was carried through a window whose beat timing could not be
     * trusted, rather than measured from one that could.
     *
     * Recorded because the two are indistinguishable afterwards and mean different things: a
     * measured alert is evidence about the patient, a held one is evidence that the system was
     * unwilling to withdraw an earlier claim while it could not see.
     */
    val held: Boolean = false
) {
    /** Signed percentage change from baseline; negative means the metric fell. */
    val percentFromBaseline: Double
        get() = if (baseline == 0.0) 0.0 else (value - baseline) / baseline * 100.0

    companion object {
        /**
         * Escalating options: a mild breach invites reducing exposure intensity, a severe one
         * puts stopping in front of the therapist. Ordered most-conservative-first so the
         * desktop can surface the leading action by default.
         */
        fun actionsFor(level: AlertLevel): List<TherapistAction> = when (level) {
            AlertLevel.NONE -> emptyList()
            AlertLevel.ELEVATED -> listOf(
                TherapistAction.DECREASE_INTENSITY,
                TherapistAction.PAUSE_SESSION
            )
            AlertLevel.HIGH -> listOf(
                TherapistAction.STOP_SESSION,
                TherapistAction.PAUSE_SESSION,
                TherapistAction.DECREASE_INTENSITY
            )
        }
    }
}

package com.iarinaihos.vret.domain.model

/** How one metric behaved across a session, relative to the calibrated baseline. */
data class MetricSummary(
    val metric: AlertMetric,
    val baseline: Double,
    val minimum: Double,
    val mean: Double,
    val maximum: Double,
    /**
     * Largest movement away from baseline in the concerning direction, as a percentage.
     * Negative for metrics that fall under stress, positive for those that rise, so the sign
     * always reads as "this is how far the wrong way it went".
     */
    val worstDeviationPercent: Double
)

/**
 * The record of a completed session, assembled from the live streams as they ran.
 *
 * Deliberately free of any storage concern: this is what gets written to the database, charted
 * in a report, or exported, but it knows about none of them.
 */
data class SessionSummary(
    val startedAtMs: Long,
    val endedAtMs: Long,
    /** The baseline every threshold in this session was judged against. */
    val baseline: CalibrationProfile,
    /** Readings computed during the session, including ones judged unreliable. */
    val sampleCount: Int,
    /** Readings that passed the quality gate and could drive alerts. */
    val reliableSampleCount: Int,
    val meanSignalQuality: Float,
    val metrics: List<MetricSummary>,
    val alertsByLevel: Map<AlertLevel, Int>,
    val alertsByMetric: Map<AlertMetric, Int>,
    /** Time spent at each alert level, from the readings themselves. */
    val timeInLevelMs: Map<AlertLevel, Long>,
    val peakAlertLevel: AlertLevel,
    val alerts: List<Alert>
) {
    val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)

    val totalAlerts: Int get() = alerts.size

    /**
     * Share of readings that were trustworthy. A low figure means the session's conclusions
     * rest on a poor recording, which the therapist should see before reading anything else.
     */
    val dataCoverage: Float
        get() = if (sampleCount == 0) 0f else reliableSampleCount.toFloat() / sampleCount

    fun summaryFor(metric: AlertMetric): MetricSummary? = metrics.firstOrNull {
        it.metric == metric
    }
}

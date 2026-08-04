package com.iarinaihos.vret.domain.analysis

import kotlin.math.roundToInt

/**
 * A rolling window of PPG samples, which is the unit HRV is actually defined over.
 *
 * The previous implementation computed RMSSD from whatever peaks fell inside a single packet -
 * a few tens of milliseconds - which cannot express beat-to-beat variability at all. HRV needs
 * tens of beats, so samples are accumulated here and analysed periodically.
 *
 * Not thread safe; callers hold it behind a single collector.
 */
class PpgWindow(private val windowMs: Long = DEFAULT_WINDOW_MS) {

    private val values = ArrayDeque<Int>()
    private val statuses = ArrayDeque<Int>()
    private val timestamps = ArrayDeque<Long>()

    val size: Int get() = values.size

    val spanMs: Long
        get() = if (timestamps.size < 2) 0L else timestamps.last() - timestamps.first()

    fun clear() {
        values.clear()
        statuses.clear()
        timestamps.clear()
    }

    /**
     * Adds one packet's samples, spreading them evenly across the interval the watch reported
     * for that batch. Real timestamps matter: assuming a fixed rate silently distorts every
     * interval whenever the sensor drops or delays a batch.
     */
    fun add(
        green: List<Int>,
        greenStatus: List<Int>,
        startMs: Long,
        endMs: Long
    ) {
        if (green.isEmpty()) return

        val span = if (endMs > startMs) endMs - startMs else 0L
        val step = if (green.size > 1) span.toDouble() / (green.size - 1) else 0.0

        for (i in green.indices) {
            values.addLast(green[i])
            statuses.addLast(greenStatus.getOrElse(i) { STATUS_UNKNOWN })
            timestamps.addLast(startMs + (step * i).roundToInt())
        }
        trim()
    }

    private fun trim() {
        val newest = timestamps.lastOrNull() ?: return
        while (timestamps.isNotEmpty() && newest - timestamps.first() > windowMs) {
            timestamps.removeFirst()
            values.removeFirst()
            statuses.removeFirst()
        }
    }

    /**
     * Sampling rate implied by the samples actually received, rather than the nominal rate.
     * Returns 0 when the window is too short to infer one.
     */
    fun effectiveSamplingHz(): Int {
        if (values.size < 2 || spanMs <= 0L) return 0
        return ((values.size - 1) * 1000.0 / spanMs).roundToInt()
    }

    fun snapshot(): Snapshot = Snapshot(
        green = values.toList(),
        greenStatus = statuses.toList(),
        samplingHz = effectiveSamplingHz(),
        startMs = timestamps.firstOrNull() ?: 0L,
        endMs = timestamps.lastOrNull() ?: 0L
    )

    data class Snapshot(
        val green: List<Int>,
        val greenStatus: List<Int>,
        val samplingHz: Int,
        val startMs: Long,
        val endMs: Long
    ) {
        /** Enough signal, sampled plausibly, to be worth analysing. */
        val isAnalysable: Boolean
            get() = samplingHz > 0 && green.size > samplingHz && endMs > startMs
    }

    companion object {
        /**
         * Thirty seconds: long enough for RMSSD to be stable over enough beats, short enough
         * that the therapist sees a genuine change rather than a smeared average.
         */
        const val DEFAULT_WINDOW_MS = 30_000L
        private const val STATUS_UNKNOWN = -1
    }
}

package com.iarinaihos.vret.data.channel

import kotlinx.coroutines.flow.Flow

interface MobileChannelDataSource {

    /** Newline-delimited PPG packets streamed from the watch during a session. */
    fun getPpgStream(): Flow<String>

    /**
     * Newline-delimited accelerometer packets, streamed alongside PPG for the same session.
     *
     * Separate stream, same channel mechanism and same cadence, so the two can be aligned by
     * timestamp rather than by arrival order.
     */
    fun getAccelStream(): Flow<String>

    /** Newline-delimited ECG packets streamed from the watch during calibration. */
    fun getEcgStream(): Flow<String>
}

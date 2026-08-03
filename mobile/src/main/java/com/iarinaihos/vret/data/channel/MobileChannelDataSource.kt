package com.iarinaihos.vret.data.channel

import kotlinx.coroutines.flow.Flow

interface MobileChannelDataSource {

    /** Newline-delimited PPG packets streamed from the watch during a session. */
    fun getPpgStream(): Flow<String>

    /** Newline-delimited ECG packets streamed from the watch during calibration. */
    fun getEcgStream(): Flow<String>
}

package com.iarinaihos.vret.service

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.WearableListenerService
import com.iarinaihos.vret.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Receives both streamed channels: `/ppg` during a session and `/ecg` during calibration.
 *
 * ECG uses a channel rather than a message because 30 seconds at 500 Hz is far past the
 * message size limit, and streaming lets the waveform be reviewed as it arrives.
 */
class WatchChannelListenerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        scope.launch {
            AppContainer.getChannelDataSource(this@WatchChannelListenerService)
                .handleChannelOpened(channel)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

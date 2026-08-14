package com.iarinaihos.vret.service

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.WearableListenerService
import com.iarinaihos.vret.AppContainer
import kotlinx.coroutines.launch

/**
 * Receives the streamed channels: `/ppg` and `/accel` during a session, `/ecg` during
 * calibration.
 *
 * ECG uses a channel rather than a message because 30 seconds at 500 Hz is far past the
 * message size limit, and streaming lets the waveform be reviewed as it arrives.
 *
 * Every path this service is expected to receive must also be declared as a `pathPrefix` in the
 * manifest. An undeclared path is not refused — it is simply never delivered, so the watch opens
 * the channel, nothing arrives, and neither side reports anything wrong.
 */
class WatchChannelListenerService : WearableListenerService() {

    /**
     * Read on the process scope, never on one this service owns.
     *
     * `handleChannelOpened` drains the channel until the watch closes it, which outlives this
     * service by minutes — Android destroys a `WearableListenerService` almost as soon as the
     * callback returns. A service-owned scope cancelled in `onDestroy` therefore killed the
     * reader mid-session, and the watch's `getOutputStream` was left waiting on a peer that had
     * stopped listening.
     */
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        AppContainer.channelScope.launch {
            AppContainer.getChannelDataSource(this@WatchChannelListenerService)
                .handleChannelOpened(channel)
        }
    }
}

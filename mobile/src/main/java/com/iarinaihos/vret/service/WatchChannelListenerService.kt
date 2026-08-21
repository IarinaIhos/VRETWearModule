package com.iarinaihos.vret.service

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.WearableListenerService
import com.iarinaihos.vret.AppContainer
import kotlinx.coroutines.launch

// Receives the streamed channels (/ppg and /accel).
// Every path this service receives must also be declared as a pathPrefix in the manifest
class WatchChannelListenerService : WearableListenerService() {

    /** The reader drains the channel for the whole session, while Android destroys this service
     * moments after the callback returns.*/
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        AppContainer.channelScope.launch {
            AppContainer.getChannelDataSource(this@WatchChannelListenerService)
                .handleChannelOpened(channel)
        }
    }
}

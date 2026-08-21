package com.iarinaihos.vret.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.iarinaihos.vret.WearAppContainer
import com.iarinaihos.vret.presentation.MainActivity
import kotlinx.coroutines.launch

class WearCommandListenerService : WearableListenerService() {

    private val repository by lazy { WearAppContainer.getSessionRepository(this) }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != PATH_COMMAND) return
        val command = String(messageEvent.data, Charsets.UTF_8).trim()
        Log.d(TAG, "Command received: $command")

        // Only a visible component may start the foreground service
        if (command in SENSOR_COMMANDS) bringAppToForeground()

        /** Android destroys a WearableListenerService almost as soon as this method returns,
         * so long-running commands must run on a scope the service does not own*/
        WearAppContainer.commandScope.launch {
            when (command) {
                CMD_START -> repository.startSession()
                CMD_PAUSE -> repository.pauseSession()
                CMD_RESUME -> repository.resumeSession()
                CMD_STOP -> repository.stopSession()
                else -> Log.w(TAG, "Unknown command: $command")
            }
        }
    }

    /**A background activity launch is blocked silently on modern Android, so the launch is
     * attempted and a full-screen intent is posted whenever the activity does not report
     * itself visible. MainActivity cancels the notification when it arrives by either route*/
    private fun bringAppToForeground() {
        if (MainActivity.isVisible) return

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching { startActivity(intent) }

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                COMMAND_CHANNEL_ID,
                "Session requests",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, COMMAND_CHANNEL_ID)
            .setContentTitle("Session starting")
            .setContentText("Tap to open VRET")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setFullScreenIntent(pending, true)
            .setAutoCancel(true)
            .build()
        manager.notify(COMMAND_NOTIFICATION_ID, notification)
    }

    companion object {
        /** Cancelled by MainActivity once the UI is up */
        const val COMMAND_NOTIFICATION_ID = 2

        private const val TAG = "VRET_WEAR"
        private const val PATH_COMMAND = "/cmd"
        private const val CMD_START = "START"
        private const val CMD_PAUSE = "PAUSE"
        private const val CMD_RESUME = "RESUME"
        private const val CMD_STOP = "STOP"
        private const val COMMAND_CHANNEL_ID = "vret_command_channel"

        /** Commands that start sensors, and therefore need the activity visible first */
        private val SENSOR_COMMANDS = setOf(CMD_START, CMD_RESUME)
    }
}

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WearCommandListenerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val repository by lazy { WearAppContainer.getSessionRepository(this) }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != PATH_COMMAND) return
        val command = String(messageEvent.data, Charsets.UTF_8).trim()
        Log.d(TAG, "Command received: $command")

        // Any command that starts sensors needs the activity in front, for two reasons: ECG
        // only runs in the foreground, and only a visible component may start the foreground
        // service. This listener is a background component and cannot do either itself. Once
        // that service is running the session continues with the screen off.
        if (command in SENSOR_COMMANDS) bringAppToForeground()

        scope.launch {
            when (command) {
                CMD_CALIBRATE -> repository.beginCalibration()
                CMD_START -> repository.startSession()
                CMD_PAUSE -> repository.pauseSession()
                CMD_RESUME -> repository.resumeSession()
                CMD_STOP -> repository.stopSession()
                else -> Log.w(TAG, "Unknown command: $command")
            }
        }
    }

    /**
     * Direct activity launches from a background service are restricted on modern Android,
     * so a full screen intent notification is posted as a fallback route.
     */
    private fun bringAppToForeground() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val launched = runCatching { startActivity(intent) }.isSuccess
        if (launched) return

        Log.w(TAG, "Direct activity launch blocked, falling back to a full screen intent")
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CALIBRATION_CHANNEL_ID,
                "Calibration requests",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CALIBRATION_CHANNEL_ID)
            .setContentTitle("Calibration ready")
            .setContentText("Tap to begin the ECG baseline")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setFullScreenIntent(pending, true)
            .setAutoCancel(true)
            .build()
        manager.notify(CALIBRATION_NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val PATH_COMMAND = "/cmd"
        const val CMD_CALIBRATE = "CALIBRATE"
        const val CMD_START = "START"
        const val CMD_PAUSE = "PAUSE"
        const val CMD_RESUME = "RESUME"
        const val CMD_STOP = "STOP"
        const val CALIBRATION_CHANNEL_ID = "vret_calibration_channel"
        const val CALIBRATION_NOTIFICATION_ID = 2

        /** Commands that start sensors, and therefore need the activity visible first. */
        val SENSOR_COMMANDS = setOf(CMD_CALIBRATE, CMD_START, CMD_RESUME)
    }
}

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

        // Any command that starts sensors needs the activity in front, for two reasons: ECG
        // only runs in the foreground, and only a visible component may start the foreground
        // service. This listener is a background component and cannot do either itself. Once
        // that service is running the session continues with the screen off.
        if (command in SENSOR_COMMANDS) bringAppToForeground()

        /*
         * Launched on the process scope, not one owned by this service.
         *
         * Android destroys a `WearableListenerService` almost as soon as this method returns,
         * and a scope cancelled in `onDestroy` takes the half-finished command down with it.
         * STOP survived that because it completes in milliseconds; START did not, which is why
         * the watch would acknowledge a calibration and then stream nothing.
         */
        WearAppContainer.commandScope.launch {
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
     * Brings the session UI forward so sensors can start.
     *
     * The obvious implementation does not work: a background activity launch is **blocked
     * silently** on modern Android, not refused with an exception, so `runCatching` around
     * `startActivity` reports success no matter what happened and any fallback behind that
     * check is dead code. This one attempted the launch, believed it, and never posted its own
     * notification - so a watch whose screen had slept simply ignored every command.
     *
     * There is no way to ask afterwards whether the launch worked, so the activity reports its
     * own visibility instead, and the full screen intent is posted whenever it is not already
     * in front. [MainActivity] cancels the notification when it arrives by either route.
     */
    private fun bringAppToForeground() {
        if (MainActivity.isVisible) return

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        // Still attempted: it succeeds while the app is recently foregrounded, which avoids a
        // notification in the common case of two commands in quick succession.
        runCatching { startActivity(intent) }

        Log.i(TAG, "Posting full screen intent to bring the session UI forward")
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
            .setContentTitle("Session starting")
            .setContentText("Tap to open VRET")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setFullScreenIntent(pending, true)
            .setAutoCancel(true)
            .build()
        manager.notify(CALIBRATION_NOTIFICATION_ID, notification)
    }

    companion object {
        /** Cancelled by MainActivity once the UI is up, whichever route brought it there. */
        const val CALIBRATION_NOTIFICATION_ID = 2

        private const val TAG = "VRET_WEAR"
        private const val PATH_COMMAND = "/cmd"
        private const val CMD_CALIBRATE = "CALIBRATE"
        private const val CMD_START = "START"
        private const val CMD_PAUSE = "PAUSE"
        private const val CMD_RESUME = "RESUME"
        private const val CMD_STOP = "STOP"
        private const val CALIBRATION_CHANNEL_ID = "vret_calibration_channel"

        /** Commands that start sensors, and therefore need the activity visible first. */
        private val SENSOR_COMMANDS = setOf(CMD_CALIBRATE, CMD_START, CMD_RESUME)
    }
}

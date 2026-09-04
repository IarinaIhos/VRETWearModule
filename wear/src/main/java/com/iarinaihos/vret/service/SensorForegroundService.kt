package com.iarinaihos.vret.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

// Keeps the continuous trackers running once the watch screen turns off
class SensorForegroundService : Service() {

    /**
     * Held for the lifetime of the service, which is the lifetime of acquisition.
     *
     * The foreground service alone keeps the process alive but not the CPU: in deep low power
     * the coroutine timers stretch, the 2 s tracker flush runs late, and delivery collapses
     * into bursts of 5-12 s between packets (measured 2026-08-25: a 314 s session stored 34
     * samples, 9% of the 1 Hz cadence). A partial wake lock keeps the flush loop on schedule.
     * The timeout is a leak backstop only - sessions run well under it, and onDestroy releases.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Promoted here rather than in onCreate so a restart also re-enters the foreground.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (e: Exception) {
            // The health service type requires a granted sensor permission first.
            Log.e(TAG, "Could not enter the foreground: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply { setReferenceCounted(false) }
        }
        // Re-acquired on every (re)start; with reference counting off this is idempotent.
        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "VRET Sensor Session",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Session in progress")
            .setContentText("Monitoring heart rate and PPG")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

    companion object {
        const val CHANNEL_ID = "vret_sensor_channel"
        const val NOTIFICATION_ID = 1
        private const val TAG = "VRET_WEAR"

        private const val WAKE_LOCK_TAG = "vret:sensor-session"

        /** Backstop against a leaked lock; an exposure session ends well before this. */
        private const val WAKE_LOCK_TIMEOUT_MS = 3 * 60 * 60 * 1000L
    }
}

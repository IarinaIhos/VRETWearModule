package com.iarinaihos.vret.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.iarinaihos.vret.AppContainer
import com.iarinaihos.vret.MainActivity
import com.iarinaihos.vret.R
import com.iarinaihos.vret.domain.model.AuthState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the relay alive while nobody is looking at the phone.
 *
 * The therapist never touches this device during a session - every clinical action originates
 * on the desktop - so the app cannot rely on having its UI open. An ordinary backgrounded
 * Android process is suspended or killed at the system's discretion, which would silently stop
 * the only writer of biometric data in the system.
 *
 * The service type is `connectedDevice` for two reasons: it describes what this actually is, a
 * relay for a paired watch, and it is one of the few types Android 15 still permits to be
 * started from `BOOT_COMPLETED`. A `dataSync` service would be blocked at boot, which is
 * exactly when an unattended phone needs to come back on its own.
 */
class RelayForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification("Starting up"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )

        observeState()
        Log.i(TAG, "Relay service started")
    }

    /**
     * START_STICKY so the system brings the relay back after killing it under memory pressure.
     * The intent is not redelivered because there is nothing in it - all state comes from the
     * restored Auth session and `activeSessionId`.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun observeState() {
        val auth = AppContainer.getAuthRepository()
        val sync = AppContainer.getSessionSync(this)

        scope.launch {
            combine(auth.authState, sync.boundSessionId) { authState, sessionId ->
                authState to sessionId
            }.collect { (authState, sessionId) ->
                if (authState is AuthState.SignedIn) {
                    // Idempotent, so the repeated emissions this collector produces do not
                    // stack up listeners.
                    sync.start(authState.therapist.id)
                }
                updateNotification(describe(authState, sessionId))
            }
        }

        // Polled rather than pushed: the Data Layer has no "watch went away" callback, and the
        // desktop needs this to disable the session controls with a reason instead of letting
        // the therapist issue commands the watch will never receive.
        scope.launch {
            val transport = AppContainer.getMessageDataSource(this@RelayForegroundService)
            val presence = AppContainer.getPresencePublisher(this@RelayForegroundService)
            while (isActive) {
                presence.publishWatchReachable(transport.discoverWatchNodeId() != null)
                delay(WATCH_POLL_INTERVAL_MS)
            }
        }
    }

    private fun describe(authState: AuthState, sessionId: String?): String = when {
        authState !is AuthState.SignedIn -> "Not signed in - needs setup"
        sessionId == null -> "Signed in - no active session"
        else -> "Recording session ${sessionId.take(6)}"
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Session relay",
            // Low: this notification is a required side effect of staying alive, not something
            // that should interrupt anyone in a treatment room.
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the watch-to-cloud relay running"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(status: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VRET relay active")
            .setContentText(status)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(status: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(status))
    }

    companion object {
        private const val TAG = "VRET"
        private const val CHANNEL_ID = "vret_relay"
        private const val NOTIFICATION_ID = 4711
        private const val WATCH_POLL_INTERVAL_MS = 30_000L

        /**
         * Safe to call repeatedly - starting an already-running foreground service just
         * delivers another onStartCommand.
         */
        fun start(context: Context) {
            val intent = Intent(context, RelayForegroundService::class.java)
            context.startForegroundService(intent)
        }
    }
}

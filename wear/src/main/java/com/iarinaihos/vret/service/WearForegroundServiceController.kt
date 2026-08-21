package com.iarinaihos.vret.service

import android.content.Context
import android.content.Intent
import android.util.Log
import com.iarinaihos.vret.domain.repository.ForegroundServiceController

class WearForegroundServiceController(
    private val context: Context
) : ForegroundServiceController {

    override fun start() {
        val intent = Intent(context, SensorForegroundService::class.java)
        try {
            context.startForegroundService(intent)
        } catch (e: Exception) {
            // A background component may not start a foreground service, so MainActivity starts it once visible
            Log.d(TAG, "Deferring foreground service start to the activity: ${e.message}")
        }
    }

    override fun stop() {
        runCatching {
            context.stopService(Intent(context, SensorForegroundService::class.java))
        }.onFailure { Log.w(TAG, "Could not stop the sensor service: ${it.message}") }
    }

    private companion object {
        const val TAG = "VRET_WEAR"
    }
}

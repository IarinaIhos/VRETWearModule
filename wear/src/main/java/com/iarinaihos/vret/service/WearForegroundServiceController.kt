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
            // Throws if the process is not allowed to start a foreground service right now
            // (for example the app was never brought to the foreground on the watch).
            Log.e(TAG, "Could not start the sensor foreground service: ${e.message}")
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

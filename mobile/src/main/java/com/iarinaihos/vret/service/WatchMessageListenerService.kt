package com.iarinaihos.vret.service

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.iarinaihos.vret.AppContainer

/**
 * Single entry point for every message the watch sends. One service handling all paths keeps
 * the manifest and the wiring in one place; previously only `/calibration` was handled at all,
 * so the heart rate stream was silently discarded.
 */
class WatchMessageListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val payload = String(messageEvent.data, Charsets.UTF_8)
        val source = AppContainer.getMessageDataSource(this)

        when (messageEvent.path) {
            PATH_HR -> source.emitHrMessage(payload)
            PATH_CALIBRATION -> {
                Log.i(TAG, "Calibration summary received")
                source.emitCalibrationMessage(payload)
            }
            PATH_STATE -> source.emitStateMessage(payload)
            PATH_SENSOR_ERROR -> {
                Log.w(TAG, "Watch reported a sensor error: $payload")
                source.emitSensorErrorMessage(payload)
            }
            else -> Log.d(TAG, "Ignoring message on ${messageEvent.path}")
        }
    }

    private companion object {
        const val TAG = "VRET"
        const val PATH_HR = "/hr"
        const val PATH_CALIBRATION = "/calibration"
        const val PATH_STATE = "/state"
        const val PATH_SENSOR_ERROR = "/sensor_error"
    }
}

package com.iarinaihos.vret.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.iarinaihos.vret.WearAppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Lets adb stand in for the phone, so the session flow can be driven on a single emulator:
 *
 *   adb shell am broadcast -n com.iarinaihos.vret/com.iarinaihos.vret.debug.DebugCommandReceiver \
 *       -a com.iarinaihos.vret.DEBUG_CMD --es cmd CALIBRATE
 *
 * Lives in the debug source set, so neither this class nor its manifest registration exists
 * in a release build.
 */
class DebugCommandReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        val command = intent.getStringExtra(EXTRA_COMMAND)?.trim()?.uppercase()
        if (command == null) {
            Log.w(TAG, "DEBUG_CMD received with no --es cmd extra")
            return
        }
        Log.i(TAG, "DEBUG_CMD $command")

        val repository = WearAppContainer.getSessionRepository(context)
        scope.launch {
            when (command) {
                "CALIBRATE" -> repository.beginCalibration()
                "START" -> repository.startSession()
                "PAUSE" -> repository.pauseSession()
                "RESUME" -> repository.resumeSession()
                "STOP" -> repository.stopSession()
                else -> Log.w(TAG, "Unknown DEBUG_CMD: $command")
            }
        }
    }

    private companion object {
        const val TAG = "VRET_WEAR"
        const val EXTRA_COMMAND = "cmd"
    }
}

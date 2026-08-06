package com.iarinaihos.vret.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Brings the relay back after a reboot without anyone touching the phone.
 *
 * This is what makes the device genuinely unattended: a clinic phone that lost power overnight
 * would otherwise sit at the launcher until someone noticed, and nobody is going to notice
 * until a therapist presses "Calibrate" and nothing happens.
 *
 * No sign-in is needed on the way back - Firebase Auth restores its session from disk and
 * refreshes tokens silently, so the phone re-binds on its own.
 *
 * Note the limit: this arrives only after the device is first unlocked. Auth's persisted
 * session lives in credential-encrypted storage, which does not exist until then, so there is
 * no earlier point at which the relay could authenticate anyway. A clinic phone that reboots
 * unattended stays offline until someone unlocks it - that is a property of the platform, not
 * something to paper over.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        Log.i(TAG, "Boot completed - restarting relay")
        RelayForegroundService.start(context)
    }

    private companion object {
        const val TAG = "VRET"
    }
}

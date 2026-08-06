package com.iarinaihos.vret.data.firebase

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener

/**
 * Tells the desktop whether this phone is actually alive.
 *
 * With nobody watching the phone, a therapist pressing "Calibrate" against a dead relay would
 * see nothing happen and have no way to find out why. Presence makes that state explicit so the
 * desktop can disable the controls and say what is wrong instead of accepting commands into a
 * void.
 *
 * The `online: false` write is registered with `onDisconnect()`, which the **server** performs
 * when this client drops. That is the whole point: a phone that loses power or crashes cannot
 * write anything itself, and an app that could would not need presence in the first place.
 */
class PresencePublisher(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Exposed so the therapist record can point at this node. The desktop cannot discover it
     * otherwise: presence is keyed by device, and the RTDB rules deliberately forbid reading
     * the whole `presence` branch to go looking.
     */
    val deviceId: String = resolveDeviceId()
    private val node get() = FirebaseModule.database.reference.child(PRESENCE).child(deviceId)

    private var connectionListener: ValueEventListener? = null

    /**
     * [therapistId] is written before anything else because the RTDB rule for this node
     * authorises against it - a presence node without it is unwritable by its own owner.
     */
    fun start(therapistId: String) {
        stop()

        val connectedRef = FirebaseModule.database.getReference(".info/connected")
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (snapshot.getValue(Boolean::class.java) != true) return

                // Re-registered on every reconnect: onDisconnect handlers are consumed when they
                // fire, so a phone that drops and returns would otherwise never report offline
                // again.
                node.onDisconnect().updateChildren(
                    mapOf(
                        "online" to false,
                        "lastSeenAt" to ServerValue.TIMESTAMP
                    )
                )

                node.updateChildren(
                    mapOf(
                        "therapistId" to therapistId,
                        "online" to true,
                        "lastSeenAt" to ServerValue.TIMESTAMP
                    )
                )
                Log.i(TAG, "Presence online for device $deviceId")
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Presence listener cancelled: ${error.message}")
            }
        }

        connectedRef.addValueEventListener(listener)
        connectionListener = listener
    }

    fun publishWatchReachable(reachable: Boolean) {
        node.child("watchReachable").setValue(reachable)
    }

    fun publishWatchState(state: String) {
        node.child("watchState").setValue(state)
    }

    /**
     * Forwarded verbatim rather than reduced to a code. Some faults - a denied body-sensor
     * permission, a flat watch battery - cannot be fixed remotely at all, and the system's job
     * is to say precisely which one it is, not to pretend it can recover.
     */
    fun publishSensorError(error: String?) {
        node.child("sensorError").setValue(error)
    }

    fun stop() {
        connectionListener?.let {
            FirebaseModule.database.getReference(".info/connected").removeEventListener(it)
        }
        connectionListener = null
    }

    /**
     * ANDROID_ID is stable for the life of the install on this device, which is exactly the
     * lifetime a bound clinical device should have: reinstalling the app is a re-deployment and
     * should re-bind.
     */
    @SuppressLint("HardwareIds")
    private fun resolveDeviceId(): String =
        Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            ?: "unknown-device"

    private companion object {
        const val TAG = "VRET"
        const val PRESENCE = "presence"
    }
}

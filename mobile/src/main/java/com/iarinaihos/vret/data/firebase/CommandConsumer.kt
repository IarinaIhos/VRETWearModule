package com.iarinaihos.vret.data.firebase

import android.util.Log
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.Query
import com.google.firebase.database.ServerValue
import com.iarinaihos.vret.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Executes commands the desktop writes for this session.
 *
 * A one-way write is not good enough when nobody is watching the phone: the therapist would be
 * unable to tell "the phone never received this" from "the phone tried and failed". So every
 * command carries explicit state and moves `pending -> acknowledged -> completed | failed`,
 * and the desktop reports a command that never leaves `pending` as an unresponsive phone
 * rather than silently appearing to have worked.
 *
 * That status field is also what makes commands idempotent: a phone restarting mid-command can
 * see what it already acknowledged instead of replaying it.
 */
class CommandConsumer(
    private val sessionRepository: SessionRepository,
    private val scope: CoroutineScope
) {

    private var listener: ChildEventListener? = null
    private var query: Query? = null

    fun listen(sessionId: String) {
        stop()

        val reference = FirebaseModule.database.reference.child(COMMANDS).child(sessionId)
        val childListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previous: String?) {
                handle(snapshot)
            }

            // The desktop only ever writes new commands, but a retry that rewrites status back
            // to pending should still be picked up rather than ignored.
            override fun onChildChanged(snapshot: DataSnapshot, previous: String?) {
                handle(snapshot)
            }

            override fun onChildRemoved(snapshot: DataSnapshot) = Unit
            override fun onChildMoved(snapshot: DataSnapshot, previous: String?) = Unit

            override fun onCancelled(error: DatabaseError) {
                // Almost always a rules failure, which means sessionIndex was not written first.
                Log.e(TAG, "Command listener cancelled: ${error.message}")
            }
        }

        reference.addChildEventListener(childListener)
        listener = childListener
        query = reference
        Log.i(TAG, "Listening for commands on $sessionId")
    }

    fun stop() {
        listener?.let { query?.ref?.removeEventListener(it) }
        listener = null
        query = null
    }

    private fun handle(snapshot: DataSnapshot) {
        val status = snapshot.child("status").getValue(String::class.java)
        if (status != null && status != STATUS_PENDING) return

        val type = snapshot.child("type").getValue(String::class.java) ?: return
        val reference = snapshot.ref

        scope.launch {
            reference.child("status").setValue(STATUS_ACKNOWLEDGED)
            reference.child("acknowledgedAt").setValue(ServerValue.TIMESTAMP)

            val outcome = runCatching { execute(type) }

            if (outcome.isSuccess) {
                reference.child("status").setValue(STATUS_COMPLETED)
                reference.child("completedAt").setValue(ServerValue.TIMESTAMP)
                Log.i(TAG, "Command $type completed")
            } else {
                val reason = outcome.exceptionOrNull()?.message ?: "Unknown failure"
                reference.child("status").setValue(STATUS_FAILED)
                reference.child("error").setValue(reason)
                reference.child("completedAt").setValue(ServerValue.TIMESTAMP)
                Log.e(TAG, "Command $type failed: $reason")
            }
        }
    }

    private suspend fun execute(type: String) {
        when (type.uppercase()) {
            "CALIBRATE" -> sessionRepository.beginCalibration()
            "START" -> sessionRepository.startSession()
            "PAUSE" -> sessionRepository.pauseSession()
            "RESUME" -> sessionRepository.resumeSession()
            "STOP" -> sessionRepository.stopSession()

            // Intensity is Unity's concern. Unity subscribes to this same node through Firebase
            // rather than talking to the desktop directly, so the phone acknowledges the command
            // as delivered without acting on it - it is not the addressee.
            "DECREASE_INTENSITY", "INCREASE_INTENSITY" ->
                Log.i(TAG, "Intensity command $type is for Unity; relayed only")

            else -> throw IllegalArgumentException("Unknown command type: $type")
        }
    }

    private companion object {
        const val TAG = "VRET"
        const val COMMANDS = "commands"
        const val STATUS_PENDING = "pending"
        const val STATUS_ACKNOWLEDGED = "acknowledged"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
    }
}

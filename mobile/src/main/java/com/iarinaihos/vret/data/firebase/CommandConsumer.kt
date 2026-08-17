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
 *
 * Commands carry a `target`, because this node has more than one consumer: the phone drives the
 * watch, and the VR application will take intensity changes from the same place. Without it a
 * consumer would acknowledge work it never did - the phone reporting `completed` for a command
 * only Unity can carry out is worse than not answering at all, because the desktop believes it.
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
        val target = snapshot.child("target").getValue(String::class.java)
        val command = PhoneCommand.parse(type)

        // Addressed to another component. Silence is correct here: acknowledging would claim
        // work this device cannot do.
        if (target != null && !target.equals(TARGET_PHONE, ignoreCase = true)) return

        // Untargeted and not one of ours. Left alone rather than failed, because a command
        // without a target was not addressed to this device to begin with.
        if (command == null && target == null) return

        val reference = snapshot.ref

        scope.launch {
            reference.child("status").setValue(STATUS_ACKNOWLEDGED)
            reference.child("acknowledgedAt").setValue(ServerValue.TIMESTAMP)

            // Explicitly addressed to this device but unrecognised: that is a real failure and
            // the desktop should be told, not left waiting.
            val outcome = runCatching {
                execute(requireNotNull(command) { "Unknown command type: $type" })
            }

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

    private suspend fun execute(command: PhoneCommand) {
        when (command) {
            PhoneCommand.CALIBRATE -> sessionRepository.beginCalibration()
            PhoneCommand.CALIBRATE_MOVING -> sessionRepository.beginCalibration(moving = true)
            PhoneCommand.START -> sessionRepository.startSession()
            PhoneCommand.PAUSE -> sessionRepository.pauseSession()
            PhoneCommand.RESUME -> sessionRepository.resumeSession()
            PhoneCommand.STOP -> sessionRepository.stopSession()
        }
    }

    /**
     * The commands this device owns. Intensity changes are deliberately absent: they belong to
     * the VR application, which reads the same node with `target: "VR"`.
     */
    private enum class PhoneCommand {
        CALIBRATE, CALIBRATE_MOVING, START, PAUSE, RESUME, STOP;

        companion object {
            fun parse(raw: String): PhoneCommand? =
                entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }
    }

    private companion object {
        const val TAG = "VRET"
        const val COMMANDS = "commands"
        const val TARGET_PHONE = "PHONE"
        const val STATUS_PENDING = "pending"
        const val STATUS_ACKNOWLEDGED = "acknowledged"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
    }
}

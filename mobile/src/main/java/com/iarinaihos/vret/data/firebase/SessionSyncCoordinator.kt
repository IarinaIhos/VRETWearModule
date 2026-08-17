package com.iarinaihos.vret.data.firebase

import android.util.Log
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.iarinaihos.vret.domain.model.SessionPhase
import com.iarinaihos.vret.domain.repository.CalibrationRepository
import com.iarinaihos.vret.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * The single place the analysis pipeline meets the database.
 *
 * The pipeline already exposes everything needed as flows and knows nothing about storage; this
 * subscribes to them and fans each one out to the durable record, the live channel, or both.
 * Keeping the fan-out here is what lets the domain layer stay storage-agnostic and testable.
 *
 * The phone is the **only writer of biometric data**. The desktop writes commands and nothing
 * else, because a desktop-authored record would have silent gaps whenever it was disconnected
 * or opened late - and the phone is the one component that holds the complete data set.
 */
class SessionSyncCoordinator(
    private val sessionRepository: SessionRepository,
    private val calibrationRepository: CalibrationRepository,
    private val record: SessionRecordRepository,
    private val live: LiveSessionPublisher,
    private val presence: PresencePublisher,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val commands = CommandConsumer(sessionRepository, scope)

    private val _boundSessionId = MutableStateFlow<String?>(null)
    val boundSessionId: StateFlow<String?> = _boundSessionId.asStateFlow()

    private val _boundPatientId = MutableStateFlow<String?>(null)
    val boundPatientId: StateFlow<String?> = _boundPatientId.asStateFlow()

    private var therapistId: String? = null
    private var collecting = false
    private var activeSessionListener: ListenerRegistration? = null

    /**
     * Called once the therapist's session is restored. Auth persists across restarts, so on a
     * redeployed or rebooted phone this runs without anyone touching the device.
     */
    fun start(therapistId: String) {
        // Idempotent: the foreground service re-emits auth state on every reconnect, and
        // attaching a second activeSessionId listener would double every write that follows.
        if (this.therapistId == therapistId && collecting) return

        this.therapistId = therapistId
        presence.start(therapistId)
        publishDeviceId(therapistId)
        observeActiveSession(therapistId)
        if (!collecting) {
            collecting = true
            collectPipeline()
        }
    }

    /**
     * Records which presence node belongs to this therapist.
     *
     * Presence is keyed by device id, and the RTDB rules deliberately do not allow reading the
     * `presence` branch as a whole to search it. So the phone publishes the one pointer the
     * desktop needs, rather than the desktop being given permission to enumerate devices.
     */
    private fun publishDeviceId(therapistId: String) {
        scope.launch {
            runCatching {
                FirebaseModule.firestore.collection(THERAPISTS).document(therapistId)
                    .set(mapOf(DEVICE_ID to presence.deviceId), SetOptions.merge())
                    .await()
            }.onFailure { Log.w(TAG, "Could not publish deviceId: ${it.message}") }
        }
    }

    /**
     * Binding is driven by `therapists/{uid}.activeSessionId` so the desktop can move this phone
     * onto a session without anyone touching it. The phone-side [openSessionFor] writes the same
     * field, which is why both paths converge here.
     */
    private fun observeActiveSession(therapistId: String) {
        activeSessionListener?.remove()
        activeSessionListener = FirebaseModule.firestore
            .collection(THERAPISTS).document(therapistId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "activeSessionId listener failed: ${error.message}")
                    return@addSnapshotListener
                }
                val sessionId = snapshot?.getString(ACTIVE_SESSION_ID)
                if (sessionId.isNullOrBlank()) {
                    unbind()
                } else if (sessionId != _boundSessionId.value) {
                    // Release the session being left behind first. Moving the phone elsewhere
                    // ends that session's live data without ever stopping it, so nothing else
                    // would ever clear its index or its live node.
                    val previous = _boundSessionId.value
                    scope.launch {
                        if (previous != null) live.endSession(previous)
                        bind(sessionId)
                    }
                }
            }
    }

    private suspend fun bind(sessionId: String) {
        val therapist = therapistId ?: return
        val snapshot = runCatching {
            FirebaseModule.firestore.collection(SESSIONS).document(sessionId).get().await()
        }.getOrNull()

        val patientId = snapshot?.getString("patientId")
        if (patientId == null) {
            Log.e(TAG, "Session $sessionId has no patientId; not binding")
            return
        }

        record.resetForNewSession()
        // sessionIndex must exist before any live or command traffic, or the rules deny both.
        live.beginSession(sessionId, therapist, patientId)
        commands.listen(sessionId)

        _boundPatientId.value = patientId
        _boundSessionId.value = sessionId
        Log.i(TAG, "Bound to session $sessionId (patient $patientId)")
    }

    private fun unbind() {
        commands.stop()
        _boundSessionId.value = null
        _boundPatientId.value = null
    }

    /**
     * Creates a session for a patient and points this phone at it.
     *
     * By design the desktop does this. Until it exists, the phone can too - the document written
     * is identical, so nothing here changes when the desktop takes over.
     */
    suspend fun openSessionFor(patientId: String): Result<String> {
        val therapist = therapistId
            ?: return Result.failure(IllegalStateException("Not signed in"))

        return record.createSession(patientId, therapist).onSuccess { sessionId ->
            runCatching {
                FirebaseModule.firestore.collection(THERAPISTS).document(therapist)
                    .set(mapOf(ACTIVE_SESSION_ID to sessionId), SetOptions.merge())
                    .await()
            }.onFailure { Log.e(TAG, "Could not set activeSessionId: ${it.message}") }
        }
    }

    /** Detaches the phone from its session without ending it. */
    suspend fun closeSession() {
        val therapist = therapistId ?: return
        runCatching {
            FirebaseModule.firestore.collection(THERAPISTS).document(therapist)
                .set(mapOf(ACTIVE_SESSION_ID to ""), SetOptions.merge())
                .await()
        }
        unbind()
    }

    private fun collectPipeline() {
        scope.launch {
            // StateFlow already conflates repeats, so no distinctUntilChanged is needed here.
            sessionRepository.sessionPhase.collect { phase ->
                val sessionId = _boundSessionId.value ?: return@collect
                record.updateStatus(sessionId, phase)
                record.appendEvent(sessionId, "PHASE_${phase.name}", actor = "phone")
                live.publishPhase(sessionId, phase)

                // Re-asserted rather than set once at bind time: a stopped session that is
                // calibrated again is live once more, and its index must say so.
                if (phase != SessionPhase.STOPPED && phase != SessionPhase.ERROR) {
                    live.setActive(sessionId, true)
                }

                if (phase == SessionPhase.STOPPED || phase == SessionPhase.ERROR) {
                    // The final partial chunk would otherwise be lost, and the live node would
                    // outlive the session forever.
                    record.flushSamples(sessionId)
                    live.endSession(sessionId)
                }
            }
        }

        scope.launch {
            sessionRepository.getLiveBiometrics().collect { sample ->
                val sessionId = _boundSessionId.value ?: return@collect
                record.appendSample(sessionId, sample)
                live.publishSample(sessionId, sample)
            }
        }

        scope.launch {
            sessionRepository.getAlerts().collect { alert ->
                val sessionId = _boundSessionId.value ?: return@collect
                // Durable in Firestore, live cue in RTDB: the same breach serves two purposes.
                record.appendAlert(sessionId, alert)
                live.publishAlert(sessionId, alert)
            }
        }

        scope.launch {
            sessionRepository.ppgWaveform.collect { green ->
                val sessionId = _boundSessionId.value ?: return@collect
                live.publishWaveform(sessionId, green, NOMINAL_PPG_HZ)
            }
        }

        scope.launch {
            sessionRepository.watchState.collect { state ->
                presence.publishWatchState(state)
                _boundSessionId.value?.let { live.publishWatchState(it, state) }
            }
        }

        scope.launch {
            sessionRepository.calibrationSecondsRemaining.collect { seconds ->
                _boundSessionId.value?.let { live.publishCalibrationRemaining(it, seconds) }
            }
        }

        scope.launch {
            sessionRepository.sensorError.collect { error ->
                presence.publishSensorError(error)
                _boundSessionId.value?.let { live.publishSensorError(it, error) }
            }
        }

        scope.launch {
            calibrationRepository.calibrationProfile.filterNotNull()
                .distinctUntilChanged()
                .collect { profile ->
                    val sessionId = _boundSessionId.value ?: return@collect
                    record.writeBaseline(sessionId, profile)
                }
        }

        scope.launch {
            calibrationRepository.motionCalibration.filterNotNull()
                .distinctUntilChanged()
                .collect { cal ->
                    val sessionId = _boundSessionId.value ?: return@collect
                    record.writeMotionCalibration(sessionId, cal)
                }
        }

        scope.launch {
            sessionRepository.lastSessionSummary.filterNotNull()
                .distinctUntilChanged()
                .collect { summary ->
                    val sessionId = _boundSessionId.value ?: return@collect
                    record.writeSummary(sessionId, summary)
                }
        }
    }

    private companion object {
        const val TAG = "VRET"
        const val THERAPISTS = "therapists"
        const val SESSIONS = "sessions"
        const val ACTIVE_SESSION_ID = "activeSessionId"
        const val DEVICE_ID = "deviceId"

        /**
         * Metadata for the desktop's x-axis only. The analysis path derives its own effective
         * rate from timestamps; this never feeds a calculation.
         */
        const val NOMINAL_PPG_HZ = 25
    }
}

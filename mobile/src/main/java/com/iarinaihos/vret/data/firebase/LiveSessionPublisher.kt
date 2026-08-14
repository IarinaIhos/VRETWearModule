package com.iarinaihos.vret.data.firebase

import android.util.Log
import com.google.firebase.database.ServerValue
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.SessionPhase
import kotlinx.coroutines.tasks.await

/**
 * The live channel in the Realtime Database.
 *
 * Everything here is **overwritten, never appended**. If waveform samples accumulated, a
 * therapist opening the desktop fifteen minutes into a session would download every sample
 * recorded so far before seeing anything. Because `sample` and `waveform` are fixed-size and
 * overwritten, bandwidth is constant regardless of session length and a late-joining desktop
 * syncs instantly.
 *
 * Losing a live update is acceptable - the next one arrives a second later and this is a view,
 * not the record. Firestore holds anything that must survive.
 */
class LiveSessionPublisher {

    private val database get() = FirebaseModule.database.reference

    private var lastWaveformWriteMs = 0L
    private var lastSampleWriteMs = 0L

    /**
     * Mirrors ownership into RTDB before any live write.
     *
     * RTDB rules cannot read Firestore, where ownership actually lives, so this small mirror is
     * what the `live` and `commands` rules authorise against. Writing it first is not optional:
     * without it every subsequent write to this session is denied.
     */
    suspend fun beginSession(sessionId: String, therapistId: String, patientId: String) {
        runCatching {
            database.child(SESSION_INDEX).child(sessionId).setValue(
                mapOf(
                    "therapistId" to therapistId,
                    "patientId" to patientId,
                    "active" to true
                )
            ).await()
            Log.i(TAG, "sessionIndex written for $sessionId")
        }.onFailure { Log.e(TAG, "sessionIndex write failed: ${it.message}") }
    }

    /**
     * Keeps `sessionIndex.active` truthful.
     *
     * A session that is stopped and then calibrated again becomes live a second time, and a
     * session the phone binds away from stops being live without ever being stopped. Setting
     * this only in [beginSession] and [endSession] leaves both cases lying: one publishing live
     * data while marked inactive, the other marked active forever with nothing behind it.
     */
    fun setActive(sessionId: String, active: Boolean) {
        database.child(SESSION_INDEX).child(sessionId).child("active").setValue(active)
    }

    fun publishPhase(sessionId: String, phase: SessionPhase) {
        live(sessionId).updateChildren(
            mapOf(
                "status" to phase.name.lowercase(),
                "updatedAt" to ServerValue.TIMESTAMP
            )
        )
    }

    fun publishWatchState(sessionId: String, watchState: String) {
        live(sessionId).child("watchState").setValue(watchState)
    }

    /**
     * The calibration countdown, so the desktop can show progress rather than an unexplained
     * pause. Without it a therapist who never touches the phone has no way to tell a running
     * capture from a wedged one.
     */
    fun publishCalibrationRemaining(sessionId: String, secondsRemaining: Int) {
        live(sessionId).child("calibrationSecondsRemaining").setValue(secondsRemaining)
    }

    /**
     * Computed metrics, at most once per second. The pipeline already emits at roughly 1 Hz;
     * the throttle exists so a burst after a reconnect does not turn into a burst of writes.
     */
    fun publishSample(sessionId: String, sample: BiometricSample) {
        val now = System.currentTimeMillis()
        if (now - lastSampleWriteMs < MIN_WRITE_INTERVAL_MS) return
        lastSampleWriteMs = now

        live(sessionId).updateChildren(
            mapOf(
                "sample" to mapOf(
                    "t" to sample.timestampMs,
                    "hr" to sample.hr,
                    "rmssd" to sample.rmssd,
                    "sdnn" to sample.sdnn,
                    "pnn50" to sample.pnn50,
                    "meanRr" to sample.meanRr,
                    "anxietyIndex" to sample.anxietyIndex,
                    "alertLevel" to sample.alertLevel.name,
                    "quality" to sample.signalQuality,
                    "beats" to sample.beatCount,
                    "reliable" to sample.isReliable,
                    // Published live, not just recorded: a therapist has to be able to tell a
                    // held estimate from a measured one while the session is running, which is
                    // the only time it can change what they do.
                    "confidence" to sample.confidence,
                    // Negative means "no accelerometer data", which RTDB cannot express as an
                    // absent key inside a map it overwrites wholesale.
                    "motion" to (sample.motionLevel ?: -1.0)
                ),
                "updatedAt" to ServerValue.TIMESTAMP
            )
        )
    }

    /**
     * The PPG trace, batched to one write per second and decimated for transport.
     *
     * The sensor produces roughly 25 Hz in about five batches a second. Writing each batch would
     * be five writes a second for a display a human reads - needlessly chatty for no perceptible
     * gain, since the therapist cannot see faster than the screen refreshes.
     */
    fun publishWaveform(sessionId: String, green: List<Int>, samplingHz: Int) {
        if (green.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastWaveformWriteMs < MIN_WRITE_INTERVAL_MS) return
        lastWaveformWriteMs = now

        val window = green.takeLast(samplingHz * WAVEFORM_WINDOW_SECONDS)
        live(sessionId).updateChildren(
            mapOf(
                "waveform" to mapOf(
                    "t" to now,
                    "hz" to samplingHz,
                    "green" to window.decimateTo(MAX_WAVEFORM_POINTS)
                ),
                "updatedAt" to ServerValue.TIMESTAMP
            )
        )
    }

    /**
     * Overwrites the live cue. The durable copy is appended to Firestore separately - this one
     * exists so a desktop joining late still sees that something is wrong right now.
     */
    fun publishAlert(sessionId: String, alert: Alert) {
        live(sessionId).child("lastAlert").setValue(
            mapOf(
                "t" to alert.timestampMs,
                "metric" to alert.metric.name,
                "value" to alert.value,
                "baseline" to alert.baseline,
                "level" to alert.level.name,
                "actions" to alert.suggestedActions.map { it.name },
                "held" to alert.held
            )
        )
    }

    fun publishSensorError(sessionId: String, error: String?) {
        live(sessionId).child("sensorError").setValue(error)
    }

    /**
     * Removes the live node and marks the index inactive.
     *
     * Without this the node would outlive the session forever; the scheduled sweep exists for
     * the case where the phone dies before reaching here, not as the normal path.
     */
    suspend fun endSession(sessionId: String) {
        runCatching {
            database.child(SESSION_INDEX).child(sessionId).child("active")
                .setValue(false).await()
            database.child(LIVE).child(sessionId).removeValue().await()
            Log.i(TAG, "Live node removed for $sessionId")
        }.onFailure { Log.w(TAG, "Live cleanup failed: ${it.message}") }
    }

    private fun live(sessionId: String) = database.child(LIVE).child(sessionId)

    /**
     * Evenly samples down to at most [limit] points, keeping the trace's shape while bounding
     * the payload. Taking the first N instead would show the oldest second and drop the rest.
     */
    private fun List<Int>.decimateTo(limit: Int): List<Int> {
        if (size <= limit) return this
        val step = size.toDouble() / limit
        return (0 until limit).map { this[(it * step).toInt().coerceAtMost(lastIndex)] }
    }

    private companion object {
        const val TAG = "VRET"
        const val LIVE = "live"
        const val SESSION_INDEX = "sessionIndex"
        const val MIN_WRITE_INTERVAL_MS = 1_000L
        const val WAVEFORM_WINDOW_SECONDS = 10
        const val MAX_WAVEFORM_POINTS = 250
    }
}

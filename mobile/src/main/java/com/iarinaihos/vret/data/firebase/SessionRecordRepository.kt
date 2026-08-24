package com.iarinaihos.vret.data.firebase

import android.os.Build
import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.SetOptions
import com.iarinaihos.vret.BuildConfig
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.CalibrationProfile
import com.iarinaihos.vret.domain.model.SessionPhase
import com.iarinaihos.vret.domain.model.SessionSummary
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.util.Date

/**
 * The durable clinical record in Firestore.
 *
 * Firestore is the record; the Realtime Database is the live view. Nothing here is on the
 * display path, so latency does not matter and batching is free - which is why samples are
 * accumulated into 30 second chunks rather than written one document per second. A 30 minute
 * session becomes 60 documents instead of 1,800, and the desktop later reads a session's
 * history in 60 reads instead of 1,800.
 *
 * Field names are load-bearing: the composite indexes and the security rules both reference
 * `therapistId`, `patientId`, `startedAt` and `updatedAt` exactly as spelled here. A mismatch
 * does not error - it reads as null, and surfaces as a permission denial.
 */
class SessionRecordRepository(
    private val watchModel: String = Build.UNKNOWN
) {

    private val sessions get() = FirebaseModule.firestore.collection(SESSIONS)

    private val chunkMutex = Mutex()
    private val pending = mutableListOf<BiometricSample>()
    private var chunkStartedAtMs: Long = 0L

    /** Guards `startedAt` against being re-stamped when a paused session resumes. */
    @Volatile
    private var startedStamped = false

    /**
     * Creates the session document and returns its id.
     *
     * By design (§7) the desktop creates sessions and the phone only binds to one. Until the
     * desktop exists this is also called from the phone so the pipeline can be exercised end to
     * end; the shape written is identical either way.
     */
    suspend fun createSession(patientId: String, therapistId: String): Result<String> =
        runCatching {
            val document = sessions.document()
            val now = Timestamp(Date())

            document.set(
                mapOf(
                    "patientId" to patientId,
                    // Denormalised so rules and queries need no join back to the patient.
                    "therapistId" to therapistId,
                    "status" to STATUS_CREATED,
                    "createdAt" to now,
                    "updatedAt" to now,
                    "device" to mapOf(
                        "watchModel" to watchModel,
                        "phoneModel" to "${Build.MANUFACTURER} ${Build.MODEL}",
                        "appVersion" to BuildConfig.VERSION_NAME
                    )
                )
            ).await()

            Log.i(TAG, "Created session ${document.id} for patient $patientId")
            document.id
        }.onFailure { Log.e(TAG, "Could not create session: ${it.message}") }

    /**
     * Mirrors the phase machine onto the record. `startedAt` is stamped once, on the transition
     * into ACTIVE, because the session indexes sort on it and a value rewritten on every resume
     * would reorder a paused session in the therapist's history.
     */
    suspend fun updateStatus(sessionId: String, phase: SessionPhase) {
        val now = Timestamp(Date())
        val fields = mutableMapOf<String, Any>(
            "status" to phase.toRecordStatus(),
            "updatedAt" to now
        )
        when (phase) {
            SessionPhase.ACTIVE -> if (!startedStamped) {
                fields["startedAt"] = now
                startedStamped = true
            }
            SessionPhase.STOPPED, SessionPhase.ERROR -> fields["endedAt"] = now
            else -> Unit
        }

        runCatching {
            // Merge, never overwrite: a status update must not erase the baseline or summary.
            sessions.document(sessionId).set(fields, SetOptions.merge()).await()
        }.onFailure { Log.w(TAG, "Status write failed for $sessionId: ${it.message}") }
    }

    /** Called when binding to a new session, so its `startedAt` can be stamped once. */
    fun resetForNewSession() {
        startedStamped = false
    }

    suspend fun writeBaseline(sessionId: String, profile: CalibrationProfile) {
        runCatching {
            sessions.document(sessionId).set(
                mapOf(
                    "baseline" to mapOf(
                        "rmssd" to profile.baselineRmssd,
                        "meanRr" to profile.baselineMeanRR,
                        "pnn50" to profile.baselinePnn50,
                        "sdnn" to profile.baselineSdnn,
                        "hr" to profile.baselineHr,
                        "beatCount" to profile.beatCount,
                        "samplingHz" to profile.samplingHz,
                        "capturedAt" to Timestamp(Date(profile.timestampMs))
                    ),
                    "updatedAt" to Timestamp(Date())
                ),
                SetOptions.merge()
            ).await()
            Log.i(TAG, "Baseline written for $sessionId")
        }.onFailure { Log.e(TAG, "Baseline write failed: ${it.message}") }
    }

    /**
     * The two-phase motion calibration: Phase B's activity-matched baseline under
     * `baselineMoving` (same field names as `baseline`, so one reader serves both) and the
     * motion figures under `motionCalibration`. The artefact percentage is stored because it is
     * a per-patient finding a report should be able to cite; nothing recomputes from it.
     */
    suspend fun writeMotionCalibration(
        sessionId: String,
        cal: com.iarinaihos.vret.domain.model.MotionCalibration
    ) {
        runCatching {
            val fields = mutableMapOf<String, Any>(
                "motionCalibration" to buildMap {
                    put("mFloorG", cal.mFloorG)
                    put("stillG", cal.stillLevelG)
                    cal.movingLevelG?.let { put("movingG", it) }
                    cal.artefactPercent?.let { put("artefactPercent", it) }
                },
                "updatedAt" to Timestamp(Date())
            )
            cal.movingProfile?.let { moving ->
                fields["baselineMoving"] = mapOf(
                    "rmssd" to moving.baselineRmssd,
                    "meanRr" to moving.baselineMeanRR,
                    "pnn50" to moving.baselinePnn50,
                    "sdnn" to moving.baselineSdnn,
                    "hr" to moving.baselineHr,
                    "beatCount" to moving.beatCount,
                    "samplingHz" to moving.samplingHz,
                    "capturedAt" to Timestamp(Date(moving.timestampMs))
                )
            }
            sessions.document(sessionId).set(fields, SetOptions.merge()).await()
            Log.i(TAG, "Motion calibration written for $sessionId")
        }.onFailure { Log.e(TAG, "Motion calibration write failed: ${it.message}") }
    }

    /**
     * Buffers a reading, flushing once the buffer spans [CHUNK_SPAN_MS].
     *
     * Unreliable readings are kept rather than dropped: the summary reports data coverage, and
     * that figure is only honest if the denominator includes what was discarded.
     */
    suspend fun appendSample(sessionId: String, sample: BiometricSample) {
        val toFlush: List<BiometricSample> = chunkMutex.withLock {
            if (chunkStartedAtMs == 0L) chunkStartedAtMs = sample.timestampMs
            pending += sample

            if (sample.timestampMs - chunkStartedAtMs >= CHUNK_SPAN_MS) {
                val batch = pending.toList()
                pending.clear()
                chunkStartedAtMs = 0L
                batch
            } else {
                emptyList()
            }
        }

        if (toFlush.isNotEmpty()) writeChunk(sessionId, toFlush)
    }

    /** Writes whatever is buffered, so a stopped session does not lose its final partial chunk. */
    suspend fun flushSamples(sessionId: String) {
        val remaining = chunkMutex.withLock {
            val batch = pending.toList()
            pending.clear()
            chunkStartedAtMs = 0L
            batch
        }
        if (remaining.isNotEmpty()) writeChunk(sessionId, remaining)
    }

    private suspend fun writeChunk(sessionId: String, batch: List<BiometricSample>) {
        runCatching {
            sessions.document(sessionId)
                .collection(SAMPLE_CHUNKS)
                .document()
                .set(
                    mapOf(
                        "fromMs" to batch.first().timestampMs,
                        "toMs" to batch.last().timestampMs,
                        "samples" to batch.map { it.toMap() }
                    )
                ).await()
            Log.d(TAG, "Chunk of ${batch.size} samples written for $sessionId")
        }.onFailure { Log.e(TAG, "Chunk write failed: ${it.message}") }
    }

    suspend fun appendAlert(sessionId: String, alert: Alert) {
        runCatching {
            sessions.document(sessionId).collection(ALERTS).document().set(
                mapOf(
                    "t" to alert.timestampMs,
                    "metric" to alert.metric.name,
                    "value" to alert.value,
                    "baseline" to alert.baseline,
                    "threshold" to alert.threshold,
                    "level" to alert.level.name,
                    "suggestedActions" to alert.suggestedActions.map { it.name },
                    // "held - low confidence": carried through a window whose beat timing could
                    // not be trusted, rather than measured from one that could.
                    "held" to alert.held
                )
            ).await()
        }.onFailure { Log.e(TAG, "Alert write failed: ${it.message}") }
    }

    /** Append-only trail of phase changes and therapist actions. */
    suspend fun appendEvent(sessionId: String, type: String, actor: String, detail: String = "") {
        runCatching {
            sessions.document(sessionId).collection(EVENTS).document().set(
                mapOf(
                    "t" to System.currentTimeMillis(),
                    "type" to type,
                    "actor" to actor,
                    "detail" to detail
                )
            ).await()
        }.onFailure { Log.w(TAG, "Event write failed: ${it.message}") }
    }

    /**
     * Writes the completed record. [SessionSummary] is already storage-agnostic, so this is a
     * mapper and nothing more - the analysis layer never learns that Firestore exists.
     */
    suspend fun writeSummary(sessionId: String, summary: SessionSummary) {
        runCatching {
            sessions.document(sessionId).set(
                mapOf(
                    "summary" to mapOf(
                        "startedAtMs" to summary.startedAtMs,
                        "endedAtMs" to summary.endedAtMs,
                        "durationMs" to summary.durationMs,
                        "sampleCount" to summary.sampleCount,
                        "reliableSampleCount" to summary.reliableSampleCount,
                        "dataCoverage" to summary.dataCoverage,
                        "meanSignalQuality" to summary.meanSignalQuality,
                        "peakAlertLevel" to summary.peakAlertLevel.name,
                        "totalAlerts" to summary.totalAlerts,
                        "metrics" to summary.metrics.map {
                            mapOf(
                                "metric" to it.metric.name,
                                "baseline" to it.baseline,
                                "minimum" to it.minimum,
                                "mean" to it.mean,
                                "maximum" to it.maximum,
                                "worstDeviationPercent" to it.worstDeviationPercent
                            )
                        },
                        "alertsByLevel" to summary.alertsByLevel.mapKeys { it.key.name },
                        "alertsByMetric" to summary.alertsByMetric.mapKeys { it.key.name },
                        "timeInLevelMs" to summary.timeInLevelMs.mapKeys { it.key.name }
                    ),
                    "updatedAt" to Timestamp(Date())
                ),
                SetOptions.merge()
            ).await()
            Log.i(TAG, "Summary written for $sessionId")
        }.onFailure { Log.e(TAG, "Summary write failed: ${it.message}") }
    }

    private fun BiometricSample.toMap(): Map<String, Any> = mapOf(
        "t" to timestampMs,
        "hr" to hr,
        "rmssd" to rmssd,
        "sdnn" to sdnn,
        "pnn50" to pnn50,
        "meanRr" to meanRr,
        "anxietyIndex" to anxietyIndex,
        "alertLevel" to alertLevel.name,
        "quality" to signalQuality,
        "beats" to beatCount,
        // Stored rather than left to be recomputed downstream. The reliability threshold is a
        // clinical judgement; a reader that evaluated it again would be a second implementation
        // free to disagree with this one about the same recording.
        "reliable" to isReliable,
        /*
         * The motion terms, recorded because the fused estimate cannot be interpreted without
         * them. A reader looking at this reading months later needs to know whether it was
         * carried by HRV or by heart rate, and how much of it was held over from the previous
         * window rather than measured in this one. None of that is recoverable afterwards.
         */
        "confidence" to confidence,
        "anxietyHrv" to anxietyFromHrv,
        "anxietyHr" to anxietyFromHr,
        /*
         * The gate's verdict on this window, and whether the HRV figures are a measurement or
         * the last trusted window's, republished. A held 46.5 and a shakily measured 46.5 are
         * different clinical facts that read identically from the values alone — this is the
         * only place the difference survives the session.
         */
        "hrvQuality" to hrvQuality,
        "hrvHeld" to hrvHeld
    ) + buildMap {
        // Absent rather than sentinel: a watch with no accelerometer must be distinguishable
        // from one that reported a perfectly still wrist.
        motionLevel?.let { put("motion", it) }
        activeFraction?.let { put("motionActive", it) }
    }

    private fun SessionPhase.toRecordStatus(): String = when (this) {
        SessionPhase.IDLE -> STATUS_CREATED
        SessionPhase.CALIBRATING -> "calibrating"
        SessionPhase.READY -> "ready"
        SessionPhase.ACTIVE -> "active"
        SessionPhase.PAUSED -> "paused"
        SessionPhase.STOPPED -> "stopped"
        SessionPhase.ERROR -> "aborted"
    }

    private companion object {
        const val TAG = "VRET"
        const val SESSIONS = "sessions"
        const val SAMPLE_CHUNKS = "sampleChunks"
        const val ALERTS = "alerts"
        const val EVENTS = "events"
        const val STATUS_CREATED = "created"
        const val CHUNK_SPAN_MS = 30_000L
    }
}

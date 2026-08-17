package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.data.channel.MobileChannelDataSource
import com.iarinaihos.vret.data.dto.WatchJson
import com.iarinaihos.vret.data.message.MessageDataSource
import com.iarinaihos.vret.domain.analysis.AlertEvaluator
import com.iarinaihos.vret.domain.analysis.AnxietyEstimator
import com.iarinaihos.vret.domain.analysis.CadenceFilter
import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.MotionConfidence
import com.iarinaihos.vret.domain.analysis.MotionConfig
import com.iarinaihos.vret.domain.analysis.MotionScore
import com.iarinaihos.vret.domain.analysis.MotionWeights
import com.iarinaihos.vret.domain.analysis.MotionWindow
import com.iarinaihos.vret.domain.analysis.PpgBeatDetector
import com.iarinaihos.vret.domain.analysis.PpgWindow
import com.iarinaihos.vret.domain.analysis.SessionSummaryBuilder
import com.iarinaihos.vret.domain.model.Alert
import com.iarinaihos.vret.domain.model.AlertLevel
import com.iarinaihos.vret.domain.model.BiometricSample
import com.iarinaihos.vret.domain.model.SessionPhase
import com.iarinaihos.vret.domain.model.SessionSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

class SessionRepositoryImpl(
    private val messageDataSource: MessageDataSource,
    private val channelDataSource: MobileChannelDataSource,
    private val calibrationRepository: CalibrationRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : SessionRepository {

    private val _sessionPhase = MutableStateFlow(SessionPhase.IDLE)
    override val sessionPhase: StateFlow<SessionPhase> = _sessionPhase.asStateFlow()

    private val _watchState = MutableStateFlow("IDLE")
    override val watchState: StateFlow<String> = _watchState.asStateFlow()

    private val _latestSample = MutableStateFlow<BiometricSample?>(null)
    override val latestSample: StateFlow<BiometricSample?> = _latestSample.asStateFlow()

    private val _biometrics = MutableSharedFlow<BiometricSample>(
        replay = 0,
        extraBufferCapacity = 64
    )

    private val _alerts = MutableSharedFlow<Alert>(replay = 0, extraBufferCapacity = 32)

    private val _ppgWaveform = MutableStateFlow<List<Int>>(emptyList())
    override val ppgWaveform: StateFlow<List<Int>> = _ppgWaveform.asStateFlow()

    private val _watchHeartRate = MutableStateFlow<Int?>(null)
    override val watchHeartRate: StateFlow<Int?> = _watchHeartRate.asStateFlow()

    private val _sensorError = MutableStateFlow<String?>(null)
    override val sensorError: StateFlow<String?> = _sensorError.asStateFlow()

    private val _calibrationSecondsRemaining = MutableStateFlow(0)
    override val calibrationSecondsRemaining: StateFlow<Int> =
        _calibrationSecondsRemaining.asStateFlow()

    private val _lastSessionSummary = MutableStateFlow<SessionSummary?>(null)
    override val lastSessionSummary: StateFlow<SessionSummary?> =
        _lastSessionSummary.asStateFlow()

    override fun getLiveBiometrics(): Flow<BiometricSample> = _biometrics.asSharedFlow()
    override fun getAlerts(): Flow<Alert> = _alerts.asSharedFlow()

    private val transitionLock = Mutex()

    // The PPG window is filled by the packet collector and read by the analysis loop, which
    // are separate coroutines; PpgWindow itself is not thread safe.
    private val windowLock = Mutex()
    private val bufferLock = Mutex()

    private var watchNodeId: String? = null

    private val ecgBuffer = mutableListOf<Float>()
    private val leadOffValues = mutableListOf<Int>()
    private val ppgWindow = PpgWindow()

    /**
     * Motion config for this session.
     *
     * A field rather than a constant so calibration can replace it with per-patient thresholds
     * without anything downstream changing — see the motion-aware calibration work.
     */
    private var motionConfig = MotionConfig()

    /** Rebuilt whenever [motionConfig] changes hands, so it scores with the current floor. */
    private var motionWindow = MotionWindow(motionConfig)

    private var evaluator: AlertEvaluator? = null
    private var anxietyEstimator: AnxietyEstimator? = null
    private var summaryBuilder: SessionSummaryBuilder? = null

    /** Logged once per session, so PPG/motion alignment can be checked from a device run. */
    private var alignmentLogged = false

    /**
     * End of the last window actually analysed.
     *
     * The analysis loop runs on a fixed cadence, but the PPG window only advances when a packet
     * arrives. Without this the same window is re-analysed two to four times over, and each pass
     * emits and stores another identical sample — which is not merely wasteful: it inflates
     * `sampleCount`, and therefore `dataCoverage` and the time-in-level totals, in the session
     * report. Those are clinical figures.
     */
    private var lastAnalysedEndMs = 0L

    /** Counters behind the artefact-filter diagnostic, reported once at stop. */
    private var stillWindows = 0
    private var gatedBeforeMalik = 0
    private var gatedAfterMalik = 0

    private var calibrationJob: Job? = null
    private val sessionJobs = mutableListOf<Job>()

    init {
        // Always listening: watch state and sensor faults matter whatever phase we are in.
        scope.launch {
            messageDataSource.getStateStream().collect { raw ->
                WatchJson.watchState(raw)?.let { _watchState.value = it.state }
            }
        }
        scope.launch {
            messageDataSource.getSensorErrorStream().collect { raw ->
                WatchJson.sensorError(raw)?.let {
                    Log.w(TAG, "Watch sensor error ${it.code}: ${it.message}")
                    _sensorError.value = it.message
                }
            }
        }
        scope.launch {
            messageDataSource.getHrStream().collect { raw ->
                val packet = WatchJson.hr(raw) ?: return@collect
                // The watch's own heart rate uses the same optical sensor as PPG but a
                // different code path, so it distinguishes "sensor sees nothing" from
                // "we are reading the PPG values wrongly".
                Log.i(
                    TAG,
                    "Watch HR: ${packet.hr} bpm, status=${packet.hrStatus}, " +
                        "ibi=${packet.ibiList}"
                )
                // Surfaced even when invalid so a dropout reads as a gap, not a frozen value.
                _watchHeartRate.value = if (packet.isValid) packet.hr else null
            }
        }
    }

    // ---------------- calibration ----------------

    override suspend fun beginCalibration(moving: Boolean) {
        transitionLock.withLock {
            if (_sessionPhase.value == SessionPhase.CALIBRATING) return

            // Phase B extends a resting baseline; without one there is nothing to extend and
            // no artefact figure to define. Not a failure of the phone - just premature - so
            // it reports over the sensor-error banner rather than wrecking the session phase.
            if (moving && !calibrationRepository.hasValidProfile()) {
                _sensorError.value =
                    "Run the resting calibration first - the movement phase extends it."
                return
            }

            val nodeId = resolveWatch() ?: run {
                fail("Watch not reachable. Check that it is paired and nearby.")
                return
            }

            calibrationJob?.cancel()
            stopSessionJobs()
            bufferLock.withLock { ecgBuffer.clear() }
            // Otherwise the previous run's summary is replayed the instant the new collector
            // subscribes, ending this calibration before any ECG has arrived.
            messageDataSource.resetReplayedState()
            // Phase A starts a fresh calibration; Phase B must not wipe the resting baseline
            // it is about to be measured against.
            if (!moving) calibrationRepository.reset()
            _sensorError.value = null
            _sessionPhase.value = SessionPhase.CALIBRATING

            calibrationJob = scope.launch { runPpgCalibration(nodeId, moving) }
        }
    }

    /**
     * Captures a resting PPG window and derives the baseline from it.
     *
     * ECG would be the better source, but the Galaxy Watch electrode never closes its circuit
     * without Samsung Health Monitor configured, so ECG yields a flat trace. PPG needs no
     * finger contact and is available, at the cost of a lower sampling rate - hence a capture
     * several times longer than the 30 seconds an ECG baseline needed.
     *
     * Reuses the session's own PPG stream rather than a dedicated watch command, so the watch
     * needs no change.
     */
    private suspend fun runPpgCalibration(nodeId: String, moving: Boolean) {
        val green = mutableListOf<Int>()
        val status = mutableListOf<Int>()
        val motionG = mutableListOf<Double>()
        var firstMs = 0L
        var lastMs = 0L

        val collector = scope.launch {
            channelDataSource.getPpgStream().collect { raw ->
                val packet = WatchJson.ppg(raw) ?: return@collect
                bufferLock.withLock {
                    if (firstMs == 0L) firstMs = packet.timestampMs
                    lastMs = if (packet.endTimestampMs > 0) {
                        packet.endTimestampMs
                    } else {
                        packet.timestampMs
                    }
                    green.addAll(packet.green)
                    status.addAll(packet.greenStatus)
                }
            }
        }

        // Motion is captured during both calibration phases: Phase A measures this patient's
        // still-wrist floor, Phase B their calm walking level. The watch already streams the
        // accelerometer during any capture; until now calibration simply discarded it.
        val accelCollector = scope.launch {
            channelDataSource.getAccelStream().collect { raw ->
                val packet = WatchJson.accel(raw) ?: return@collect
                val count = packet.sampleCount
                if (count == 0) return@collect
                bufferLock.withLock {
                    for (i in 0 until count) {
                        val x = packet.x[i].toDouble()
                        val y = packet.y[i].toDouble()
                        val z = packet.z[i].toDouble()
                        val magnitude = kotlin.math.sqrt(x * x + y * y + z * z)
                        motionG.add(
                            kotlin.math.abs(magnitude / motionConfig.gravityCounts - 1.0)
                        )
                    }
                }
            }
        }

        try {
            messageDataSource.sendCommand(nodeId, CMD_START)
            for (remaining in CALIBRATION_SECONDS - 1 downTo 0) {
                delay(1_000)
                _calibrationSecondsRemaining.value = remaining
            }
            collector.cancelAndJoin()
            accelCollector.cancelAndJoin()
            messageDataSource.sendCommand(nodeId, CMD_STOP)

            val samples = bufferLock.withLock { green.toList() }
            val statuses = bufferLock.withLock { status.toList() }
            val motion = bufferLock.withLock { motionG.toList() }
            // Derived from real arrival times rather than assumed, so a throttled or delayed
            // stream does not silently distort every interval.
            val spanMs = (lastMs - firstMs).coerceAtLeast(1L)
            val effectiveHz = ((samples.size - 1) * 1000.0 / spanMs).roundToInt()
                .coerceIn(MIN_PPG_HZ, MAX_PPG_HZ)

            val motionLevel = if (motion.isEmpty()) null else motion.average()
            val mFloor = if (motion.isEmpty()) null else percentile(motion, 0.95)
            Log.i(
                TAG,
                ("PPG %s calibration captured ${samples.size} samples over ${spanMs / 1000}s " +
                    "(~$effectiveHz Hz), motion %s over ${motion.size} accel samples").format(
                    if (moving) "moving" else "resting",
                    motionLevel?.let { "mean %.4fg p95 %.4fg".format(it, mFloor) } ?: "absent"
                )
            )

            if (moving) {
                val ok = calibrationRepository.computeMovingFromPpg(
                    samples, statuses, effectiveHz, motionLevel
                )
                // Success or failure, Phase A stands and the console returns to `calibrated`.
                // ERROR here would read as "calibration abandoned" and hide a perfectly valid
                // resting baseline behind a failed optional extension.
                _sessionPhase.value = SessionPhase.READY
                if (ok) {
                    deriveMotionConfig()
                } else {
                    _sensorError.value =
                        "The movement calibration was rejected - the resting baseline is " +
                            "unchanged. Try again, walking steadily with the arm relaxed."
                }
            } else {
                val ok = calibrationRepository.computeRestingFromPpg(
                    samples, statuses, effectiveHz, motionLevel, mFloor
                )
                _sessionPhase.value = if (ok) SessionPhase.READY else SessionPhase.ERROR
                if (ok) {
                    deriveMotionConfig()
                } else {
                    _sensorError.value =
                        "Could not find a stable pulse. Wear the watch snugly and stay still."
                }
            }
        } catch (e: CancellationException) {
            collector.cancel()
            accelCollector.cancel()
            throw e
        } catch (e: Exception) {
            collector.cancelAndJoin()
            accelCollector.cancelAndJoin()
            fail("Calibration failed: ${e.message}")
        }
    }

    /**
     * Replaces the generic motion bands with ones derived from this patient's own calibration.
     *
     * Done here rather than at session start so the very first session after calibrating
     * already runs on the patient's numbers, and logged so the substitution is visible.
     */
    private fun deriveMotionConfig() {
        val cal = calibrationRepository.motionCalibration.value ?: return
        motionConfig = MotionConfig.fromCalibration(cal, motionConfig)
        Log.i(
            TAG,
            ("Per-patient motion config: mFloor=%.4fg hrvBand=%.3f..%.3fg " +
                "hrBand=%.3f..%.3fg").format(
                motionConfig.mFloor,
                motionConfig.motionLowHrv,
                motionConfig.motionHighHrv,
                motionConfig.motionLowHr,
                motionConfig.motionHighHr
            )
        )
    }

    private fun percentile(values: List<Double>, fraction: Double): Double {
        val sorted = values.sorted()
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    /**
     * Accumulates the streamed ECG waveform, then runs R-peak detection once the watch reports
     * the capture is finished. Detection happens here rather than on the watch because the
     * phone has the CPU budget for it.
     */
    private suspend fun runCalibration() {
        leadOffValues.clear()
        val collector = scope.launch {
            channelDataSource.getEcgStream().collect { raw ->
                WatchJson.ecg(raw)?.let { packet ->
                    // Recorded so the LEAD_OFF encoding can be verified rather than assumed.
                    // Our reading of "0 means the finger completes the circuit" came from the
                    // field name alone and has never been confirmed against hardware.
                    leadOffValues.add(packet.leadOff)
                    bufferLock.withLock { ecgBuffer.addAll(packet.ecgMv) }
                }
            }
        }

        try {
            // The summary arrives exactly once, when the watch finishes its 30 second capture.
            val raw = messageDataSource.getCalibrationStream().first()
            // Stop accumulating before the buffer is read, so the waveform is not being
            // appended to while detection runs over it.
            collector.cancelAndJoin()
            finishCalibration(WatchJson.calibrationSummary(raw))
        } catch (e: CancellationException) {
            collector.cancel()
            throw e
        } catch (e: Exception) {
            collector.cancelAndJoin()
            fail("Calibration failed: ${e.message}")
        }
    }

    private suspend fun finishCalibration(
        summary: com.iarinaihos.vret.data.dto.CalibrationSummaryDto?
    ) {
        if (summary == null) {
            fail("Calibration produced no summary.")
            return
        }
        if (!summary.complete) {
            fail("The watch could not capture a usable ECG. Check finger contact on the crown.")
            return
        }

        val waveform = bufferLock.withLock { ecgBuffer.toList() }
        // contactLossCount is the watch's own LEAD_OFF tally. A high value means the electrode
        // circuit was open, which produces a saturated or flat trace containing no ECG at all -
        // a very different problem from detection failing on a real signal.
        Log.i(
            TAG,
            "Calibration finished: ${waveform.size} ECG samples at ${summary.samplingHz} Hz, " +
                "contactLossCount=${summary.contactLossCount}"
        )
        // If only one distinct value ever appears, the flag is not tracking contact at all and
        // our interpretation of it is wrong. If it varies, it is real and the circuit is
        // genuinely opening and closing.
        Log.i(
            TAG,
            "LEAD_OFF values seen: ${leadOffValues.distinct().sorted()} " +
                "(${leadOffValues.size} packets, " +
                "${leadOffValues.count { it == 0 }} reported as contact)"
        )

        val ok = calibrationRepository.computeFromEcg(waveform, summary.samplingHz)
        _sessionPhase.value = if (ok) SessionPhase.READY else SessionPhase.ERROR
        if (!ok) {
            Log.w(TAG, "Baseline rejected: too few usable beats")
        }
    }

    // ---------------- session ----------------

    override suspend fun startSession() {
        transitionLock.withLock {
            val profile = calibrationRepository.calibrationProfile.value ?: run {
                fail("Calibrate first: alert thresholds are derived from the ECG baseline.")
                return
            }
            val nodeId = resolveWatch() ?: run {
                fail("Watch not reachable.")
                return
            }

            calibrationJob?.cancel()
            calibrationJob = null
            ppgWindow.clear()
            // Rebuilt rather than cleared, so the session scores against the per-patient floor
            // calibration just derived instead of the defaults the old instance was born with.
            motionWindow = MotionWindow(motionConfig)
            alignmentLogged = false
            lastAnalysedEndMs = 0L
            stillWindows = 0
            gatedBeforeMalik = 0
            gatedAfterMalik = 0
            _latestSample.value = null
            // Thresholds come from this patient's own baseline, so the evaluator is rebuilt
            // per session rather than reused across patients.
            evaluator = AlertEvaluator(profile, config = motionConfig)
            // Carries the smoothed estimate across windows, so it is per-session too. Handed
            // the motion calibration so its baselines can follow the patient's activity.
            anxietyEstimator = AnxietyEstimator(
                profile,
                motionConfig,
                calibrationRepository.motionCalibration.value
            )
            // Only started fresh here, not on resume, so a paused session stays one record.
            summaryBuilder = SessionSummaryBuilder(profile, System.currentTimeMillis())
            _lastSessionSummary.value = null

            launchSessionJobs()
            messageDataSource.sendCommand(nodeId, CMD_START)
            _sessionPhase.value = SessionPhase.ACTIVE
        }
    }

    override suspend fun pauseSession() {
        transitionLock.withLock {
            watchNodeId?.let { messageDataSource.sendCommand(it, CMD_PAUSE) }
            stopSessionJobs()
            _sessionPhase.value = SessionPhase.PAUSED
        }
    }

    override suspend fun resumeSession() {
        transitionLock.withLock {
            val nodeId = watchNodeId ?: resolveWatch() ?: return
            ppgWindow.clear()
            motionWindow.clear()
            launchSessionJobs()
            messageDataSource.sendCommand(nodeId, CMD_RESUME)
            _sessionPhase.value = SessionPhase.ACTIVE
        }
    }

    override suspend fun stopSession() {
        transitionLock.withLock {
            watchNodeId?.let { messageDataSource.sendCommand(it, CMD_STOP) }
            calibrationJob?.cancel()
            calibrationJob = null
            stopSessionJobs()

            // Built before the evaluator is cleared, so the record keeps the session's alerts.
            summaryBuilder?.let { builder ->
                val summary = builder.build(System.currentTimeMillis())
                _lastSessionSummary.value = summary
                Log.i(
                    TAG,
                    "Session summary: ${summary.durationMs / 1000}s, " +
                        "${summary.sampleCount} samples, ${summary.totalAlerts} alerts, " +
                        "peak ${summary.peakAlertLevel}"
                )
            }
            logMalikEffect()
            summaryBuilder = null

            evaluator?.reset()
            _sessionPhase.value = SessionPhase.STOPPED
        }
    }

    private fun launchSessionJobs() {
        sessionJobs += scope.launch {
            channelDataSource.getPpgStream().collect { raw ->
                val packet = WatchJson.ppg(raw) ?: return@collect
                val waveform = windowLock.withLock {
                    ppgWindow.add(
                        green = packet.green,
                        greenStatus = packet.greenStatus,
                        startMs = packet.timestampMs,
                        endMs = if (packet.endTimestampMs > 0) {
                            packet.endTimestampMs
                        } else {
                            packet.timestampMs
                        }
                    )
                    ppgWindow.snapshot().green.takeLast(WAVEFORM_SAMPLES)
                }
                _ppgWaveform.value = waveform
            }
        }

        // Motion arrives on its own channel and is buffered independently. It is never joined to
        // a PPG packet on arrival - the two streams batch at different rates - only by timestamp
        // when a window is scored.
        sessionJobs += scope.launch {
            channelDataSource.getAccelStream().collect { raw ->
                val packet = WatchJson.accel(raw) ?: return@collect
                if (packet.sampleCount == 0) return@collect
                windowLock.withLock {
                    motionWindow.add(
                        x = packet.x,
                        y = packet.y,
                        z = packet.z,
                        startMs = packet.timestampMs,
                        endMs = if (packet.endTimestampMs > 0) {
                            packet.endTimestampMs
                        } else {
                            packet.timestampMs
                        }
                    )
                }
            }
        }

        // HRV is defined over a window of beats, so it is recomputed on a cadence rather than
        // per packet.
        sessionJobs += scope.launch {
            while (true) {
                delay(ANALYSIS_INTERVAL_MS)
                analyseWindow()
            }
        }
    }

    private suspend fun analyseWindow() {
        // Both read under one lock so the motion score describes the same instant the PPG
        // snapshot does. Taking them separately would let a packet land in between and score a
        // window against motion it did not contain.
        val (snapshot, motion) = windowLock.withLock {
            val ppg = ppgWindow.snapshot()
            ppg to motionWindow.scoreOver(ppg.startMs, ppg.endMs)
        }
        if (!snapshot.isAnalysable) return
        // Nothing new has arrived since the last pass, so there is nothing new to say.
        if (snapshot.endMs <= lastAnalysedEndMs) return
        val profile = calibrationRepository.calibrationProfile.value ?: return
        lastAnalysedEndMs = snapshot.endMs

        logAlignmentOnce(snapshot, motion)

        val detection = PpgBeatDetector.detect(
            green = snapshot.green,
            greenStatus = snapshot.greenStatus,
            samplingHz = snapshot.samplingHz
        )

        val intervals = detection.rrIntervalsMs
        // Gap-aware: successive differences are taken only between intervals that were adjacent
        // in the recording and both survived the artefact filter.
        val rmssd = HrvMetrics.rmssd(detection.series)

        /*
         * Heart rate through movement: cadence-informed peak rejection, HR path only.
         *
         * A minority of intervals matching the step period are steps read as beats, and pulling
         * them out recovers the rate. HRV is left alone — its weight is already zero at these
         * motion levels, and timing cannot be repaired by deletion. Only applied while moving:
         * a still window has no cadence, and a spurious match against one would delete beats.
         */
        val cadence = motion?.cadenceHz
        var hrSeries = detection.series
        var cadenceRejected = 0
        var cadenceAmbiguous = false
        if (cadence != null && motion.motionLevel >= motionConfig.motionLowHr) {
            val filtered = CadenceFilter.apply(detection.series, cadence)
            cadenceAmbiguous = filtered.ambiguous
            // Falls back to the unfiltered series when too little survives: a rate from two
            // intervals is worse than a slightly contaminated one from twenty.
            if (!filtered.ambiguous && filtered.rejected > 0 &&
                filtered.series.size >= PpgBeatDetector.MIN_INTERVALS_FOR_HRV
            ) {
                hrSeries = filtered.series
                cadenceRejected = filtered.rejected
            }
        }
        val hr = HrvMetrics.heartRate(hrSeries.intervals)

        if (cadenceRejected > 0 || cadenceAmbiguous) {
            Log.i(
                TAG,
                ("cadence %.2fHz at %.3fg: %s").format(
                    cadence,
                    motion?.motionLevel ?: 0.0,
                    if (cadenceAmbiguous) {
                        "ambiguous - rhythm may genuinely be at cadence, nothing rejected"
                    } else {
                        "$cadenceRejected step-locked interval(s) removed from the HR path"
                    }
                )
            )
        }

        // The same measure that guards the calibration baseline, applied per window: does the
        // number of peaks found agree with the rhythm the surviving intervals describe?
        val consistency = HrvMetrics.detectionConsistency(
            beatCount = detection.peakIndices.size,
            durationMs = snapshot.endMs - snapshot.startMs,
            rrIntervalsMs = intervals
        )

        val sdnn = HrvMetrics.sdnn(intervals)
        val weights = MotionConfidence.weightsFor(motion, consistency, rmssd, sdnn, motionConfig)
        // Motion level travels into the estimator so its baselines can follow the patient's
        // activity between the calibrated still and moving anchors.
        val estimate = anxietyEstimator?.update(rmssd, hr, weights, motion?.motionLevel)

        recordMalikEffect(detection, motion, consistency, weights)
        logWindow(snapshot, motion, detection, consistency, rmssd, sdnn, weights)

        val sample = BiometricSample(
            timestampMs = snapshot.endMs,
            hr = hr,
            rmssd = rmssd,
            pnn50 = HrvMetrics.pnn50(detection.series),
            sdnn = sdnn,
            meanRr = HrvMetrics.meanRr(intervals),
            // The fused, smoothed estimate - so the chart, the alerts and the report all read
            // the same number. The unfused terms travel alongside it.
            anxietyIndex = estimate?.smoothed?.toFloat()
                ?: HrvMetrics.anxietyIndex(rmssd, profile.baselineRmssd),
            anxietyFromHrv = estimate?.fromHrv?.toFloat()
                ?: HrvMetrics.anxietyIndex(rmssd, profile.baselineRmssd),
            anxietyFromHr = estimate?.fromHr?.toFloat() ?: 0f,
            confidence = weights.confidence.toFloat(),
            motionLevel = motion?.motionLevel,
            activeFraction = motion?.activeFraction,
            alertLevel = AlertLevel.NONE,
            signalQuality = detection.signalQuality,
            beatCount = intervals.size
        )

        // Gated on the HRV weight, not on `confidence` - the latter is the maximum of the two
        // and stays high on heart rate alone, which is exactly what cannot attribute a rise.
        val alerts = evaluator?.evaluate(sample, weights.hrv).orEmpty()
        val withLevel = sample.copy(
            alertLevel = evaluator?.overallLevel() ?: AlertLevel.NONE
        )

        _latestSample.value = withLevel
        _biometrics.tryEmit(withLevel)
        summaryBuilder?.addSample(withLevel)
        alerts.forEach {
            _alerts.tryEmit(it)
            summaryBuilder?.addAlert(it)
        }
    }

    /**
     * One line per window, carrying the four quantities the motion-staircase test needs.
     *
     * Motion, detection consistency, surviving interval count and RMSSD have to be read from the
     * same window to be worth anything: the point of the exercise is to plot consistency against
     * motion and find the level at which beat detection breaks, and quantities gathered from
     * different windows cannot answer that. They are logged together for that reason rather than
     * left to be correlated by timestamp across separate lines.
     *
     * One line a second is affordable and stops the moment the session does.
     */
    private fun logWindow(
        snapshot: PpgWindow.Snapshot,
        motion: MotionScore?,
        detection: PpgBeatDetector.Result,
        consistency: Double,
        rmssd: Double,
        sdnn: Double,
        weights: MotionWeights
    ) {
        // Before and after the artefact filter on the same line, so its effect on this window is
        // readable without joining two logs.
        val before = detection.intervalsBeforeMalik
        Log.i(
            TAG,
            ("window t=${snapshot.endMs} motion=%s consistency=%.3f " +
                "iv_pre=%d rejected=%d iv=%d " +
                "rmssd_pre=%.1f sdnn_pre=%.1f rmssd=%.1f sdnn=%.1f " +
                "w_motion=%.2f w_consistency=%.2f w_ratio=%.2f w_hrv=%.2f w_hr=%.2f").format(
                motion?.let { "%.4f".format(it.motionLevel) } ?: "n/a",
                consistency,
                before.size,
                detection.rejectedByMalik,
                detection.rrIntervalsMs.size,
                HrvMetrics.rmssd(before),
                HrvMetrics.sdnn(before),
                rmssd,
                sdnn,
                weights.hrvFromMotion,
                weights.hrvFromConsistency,
                weights.hrvFromRatio,
                weights.hrv,
                weights.hr
            )
        )
    }

    /**
     * Counts how many still windows the alert gate would have rejected with and without the
     * artefact filter.
     *
     * Reported as a diagnostic rather than as a score to improve. A fraction that stays high
     * after filtering does not mean the filter failed — it means either the detector is wrong
     * in a way a local-median rule cannot reach, or `RATIO_HIGH` is set too tight. Both are
     * findings, and neither is visible without the counterfactual.
     */
    private fun recordMalikEffect(
        detection: PpgBeatDetector.Result,
        motion: MotionScore?,
        consistency: Double,
        weights: MotionWeights
    ) {
        val level = motion?.motionLevel ?: return
        if (level >= STILL_MOTION_G) return

        stillWindows++
        if (weights.hrv < motionConfig.wHrvAlertMin) gatedAfterMalik++

        val before = detection.intervalsBeforeMalik
        val weightsBefore = MotionConfidence.weightsFor(
            score = motion,
            consistency = consistency,
            rmssd = HrvMetrics.rmssd(before),
            sdnn = HrvMetrics.sdnn(before),
            config = motionConfig
        )
        if (weightsBefore.hrv < motionConfig.wHrvAlertMin) gatedBeforeMalik++
    }

    private fun logMalikEffect() {
        if (stillWindows == 0) return
        Log.i(
            TAG,
            ("Artefact filter over %d still windows (<%.2fg): below the alert gate " +
                "before=%d (%.0f%%) after=%d (%.0f%%)").format(
                stillWindows,
                STILL_MOTION_G,
                gatedBeforeMalik,
                100.0 * gatedBeforeMalik / stillWindows,
                gatedAfterMalik,
                100.0 * gatedAfterMalik / stillWindows
            )
        )
    }

    /**
     * The alignment acceptance check, reported once per session.
     *
     * Everything in the motion-weighting scheme rests on the two streams describing the same
     * stretch of time, and nothing else in the system would notice if they did not - a
     * misaligned score is a plausible-looking number attached to the wrong window. This prints
     * the evidence needed to confirm it from a single device run: both spans, both counts, and
     * the offsets at each end.
     */
    private fun logAlignmentOnce(snapshot: PpgWindow.Snapshot, motion: MotionScore?) {
        if (alignmentLogged) return
        alignmentLogged = true

        if (motion == null) {
            Log.w(
                TAG,
                "Motion alignment: no accelerometer samples cover the PPG window " +
                    "${snapshot.startMs}..${snapshot.endMs}. Windows will be fully trusted, " +
                    "which reproduces the pre-motion behaviour."
            )
            return
        }

        val ppgSpan = snapshot.endMs - snapshot.startMs
        val ppgPeriodMs = if (snapshot.samplingHz > 0) 1000.0 / snapshot.samplingHz else 0.0
        val accelHz = if (motion.spanMs > 0) {
            (motion.sampleCount - 1) * 1000.0 / motion.spanMs
        } else {
            0.0
        }
        // Parenthesised before `.format`, otherwise it binds to the last literal alone and the
        // placeholders in the earlier fragments are printed verbatim.
        Log.i(
            TAG,
            ("Motion alignment: ppg=${snapshot.green.size} samples over ${ppgSpan}ms " +
                "at ${snapshot.samplingHz}Hz (period %.1fms), accel=${motion.sampleCount} " +
                "samples over ${motion.spanMs}ms at %.1fHz. A healthy capture has accel " +
                "covering the full PPG span.").format(ppgPeriodMs, accelHz)
        )

        // Peak and active fraction only. The weights are on every `window` line, so repeating
        // them here would be two accounts of the same window that could drift apart.
        Log.i(
            TAG,
            "Motion first window: level=%.4fg peak=%.4fg active=%.0f%%".format(
                motion.motionLevel,
                motion.peakLevel,
                motion.activeFraction * 100
            )
        )
    }

    private suspend fun stopSessionJobs() {
        sessionJobs.forEach { it.cancelAndJoin() }
        sessionJobs.clear()
    }

    // ---------------- shared ----------------

    private suspend fun resolveWatch(): String? {
        val nodeId = watchNodeId ?: messageDataSource.discoverWatchNodeId()
        watchNodeId = nodeId
        return nodeId
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        _sensorError.value = message
        _sessionPhase.value = SessionPhase.ERROR
    }

    private companion object {
        const val TAG = "VRET"
        const val CMD_CALIBRATE = "CALIBRATE"
        const val CMD_START = "START"
        const val CMD_PAUSE = "PAUSE"
        const val CMD_RESUME = "RESUME"
        const val CMD_STOP = "STOP"

        /** How often the rolling window is re-analysed. */
        const val ANALYSIS_INTERVAL_MS = 1_000L

        /**
         * Two minutes. Longer than the 30 seconds an ECG baseline needed, because PPG samples
         * at 25 Hz rather than 500 Hz and is noisier, so more beats are required for RMSSD to
         * settle.
         */
        const val CALIBRATION_SECONDS = 120

        /** Below this the wrist counts as still for the artefact-filter diagnostic. */
        const val STILL_MOTION_G = 0.02

        const val MIN_PPG_HZ = 10
        const val MAX_PPG_HZ = 100

        /** Roughly ten seconds of green channel at 25 Hz, for the live waveform. */
        const val WAVEFORM_SAMPLES = 250
    }
}

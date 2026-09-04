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

    /** The PPG window is filled by the packet collector and read by the analysis loop, which
     * are separate coroutines; PpgWindow itself is not thread safe*/
    private val windowLock = Mutex()
    private val bufferLock = Mutex()

    private var watchNodeId: String? = null

    private val ppgWindow = PpgWindow()

    /** A field rather than a constant, so calibration can replace it with per-patient bands*/
    private var motionConfig = MotionConfig()

    /** Rebuilt whenever motionConfig changes, so it scores with the current floor*/
    private var motionWindow = MotionWindow(motionConfig)

    private var evaluator: AlertEvaluator? = null
    private var anxietyEstimator: AnxietyEstimator? = null
    private var summaryBuilder: SessionSummaryBuilder? = null

    /** Logged once per session, so PPG/motion alignment can be checked from a device run*/
    private var alignmentLogged = false

    /** End of the last window analysed. The analysis loop runs on a fixed cadence but the
     * window only advances when a packet arrives; without this guard the same window would be
     * analysed several times and each pass would store another identical sample, inflating
     * sampleCount and dataCoverage in the report*/
    private var lastAnalysedEndMs = 0L

    /** Counters behind the artefact-filter diagnostic, reported once at stop*/
    private var stillWindows = 0
    private var gatedBeforeMalik = 0
    private var gatedAfterMalik = 0

    /**
     * The HRV figures of the last window that passed the quality gate, republished (flagged
     * held) over windows that fail it. Junk never reaches the screen; absence of trust is
     * shown as a held value, exactly like motion-obscured windows already are.
     */
    private var lastTrustedHrv: TrustedHrv? = null

    /** RMSSD of recent gate-passing windows, newest last, for the published median. */
    private val trustedRmssd = ArrayDeque<Double>()

    private data class TrustedHrv(
        val rmssd: Double,
        val sdnn: Double,
        val pnn50: Double,
        val meanRr: Double
    )

    private fun median(values: Collection<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle]
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }

    private var calibrationJob: Job? = null
    private val sessionJobs = mutableListOf<Job>()

    init {
        //  watch state and sensor faults matter whatever phase we are in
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
                /** independent cross-check: same sensor, different code path, to separate
                 * sensor failure from parsing failure */
                Log.i(
                    TAG,
                    "Watch HR: ${packet.hr} bpm, status=${packet.hrStatus}, " +
                        "ibi=${packet.ibiList}"
                )
                // Surfaced even when invalid so a dropout reads as a gap not a frozen value.
                _watchHeartRate.value = if (packet.isValid) packet.hr else null
            }
        }
    }
    
    override suspend fun beginCalibration(moving: Boolean) {
        transitionLock.withLock {
            if (_sessionPhase.value == SessionPhase.CALIBRATING) return

            // Phase B extends a resting baseline, so without one it cannot run; reported on
            // the banner instead of setting ERROR, since nothing is actually broken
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
            // Drops the replayed watch state, so this run starts from what the watch says now.
            messageDataSource.resetReplayedState()
            // Phase A starts a fresh calibration; Phase B must not wipe the resting baseline
            // it is about to be measured against.
            if (!moving) calibrationRepository.reset()
            _sensorError.value = null
            _sessionPhase.value = SessionPhase.CALIBRATING

            calibrationJob = scope.launch { runPpgCalibration(nodeId, moving) }
        }
    }

    /** Captures a PPG window and derives the baseline from it. Reuses the session's own PPG
     * stream rather than a dedicated watch command, so the watch needs no calibration mode*/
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

        // motion is captured in both phases: Phase A measures the still-wrist floor,
        // Phase B the calm walking level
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
            // effective rate from real arrival times, not the nominal 25 Hz; a delayed or
            // throttled stream would otherwise distort every interval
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
                // success or failure, Phase A stands; ERROR here would hide a valid resting
                // baseline behind a failed optional extension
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

    /** Replaces the generic motion bands with ones derived from this patient's calibration.
     * Done here so the first session after calibrating already runs on the patient's numbers*/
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

    override suspend fun startSession() {
        transitionLock.withLock {
            val profile = calibrationRepository.calibrationProfile.value ?: run {
                fail("Calibrate first: alert thresholds are derived from the baseline.")
                return
            }
            val nodeId = resolveWatch() ?: run {
                fail("Watch not reachable.")
                return
            }

            calibrationJob?.cancel()
            calibrationJob = null
            ppgWindow.clear()
            // rebuilt rather than cleared, so the session scores against the per-patient bands
            motionWindow = MotionWindow(motionConfig)
            alignmentLogged = false
            lastAnalysedEndMs = 0L
            stillWindows = 0
            gatedBeforeMalik = 0
            gatedAfterMalik = 0
            lastTrustedHrv = null
            trustedRmssd.clear()
            _latestSample.value = null
            // thresholds come from this patient's baseline, so both are rebuilt per session
            evaluator = AlertEvaluator(profile, config = motionConfig)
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

        /** motion is buffered independently; the two streams batch at different rates => matched
         * by timestamp when a window is scored, not on arrival*/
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

        // HRV is computed over a window of beats, so it is recomputed once per second not per packet
        sessionJobs += scope.launch {
            while (true) {
                delay(ANALYSIS_INTERVAL_MS)
                analyseWindow()
            }
        }
    }

    private suspend fun analyseWindow() {
        // read together under the lock so both cover the same time span
        val (snapshot, motion) = windowLock.withLock {
            val ppg = ppgWindow.snapshot()
            ppg to motionWindow.scoreOver(ppg.startMs, ppg.endMs)
        }
        if (!snapshot.isAnalysable) return
        // skip when no new packet arrived since the last pass
        if (snapshot.endMs <= lastAnalysedEndMs) return
        val profile = calibrationRepository.calibrationProfile.value ?: return
        lastAnalysedEndMs = snapshot.endMs

        logAlignmentOnce(snapshot, motion)

        val detection = PpgBeatDetector.detect(
            green = snapshot.green,
            greenStatus = snapshot.greenStatus,
            samplingHz = snapshot.samplingHz,
            // The patient's own resting rhythm sets the minimum beat spacing: a fixed 300 ms
            // lets the dicrotic notch through at slow resting rates, and each notch counted
            // as a beat pins RMSSD high for the whole session.
            refractoryMs = PpgBeatDetector.refractoryFromBaseline(profile.baselineMeanRR)
        )

        val intervals = detection.rrIntervalsMs
        // no successive difference is taken across a removed interval
        val rmssd = HrvMetrics.rmssd(detection.series)

        // while moving, drop intervals that match the step period (steps read as beats);
        // applied to the HR series only, HRV is left untouched
        val cadence = motion?.cadenceHz
        var hrSeries = detection.series
        var cadenceRejected = 0
        var cadenceAmbiguous = false
        if (cadence != null && motion.motionLevel >= motionConfig.motionLowHr) {
            val filtered = CadenceFilter.apply(detection.series, cadence)
            cadenceAmbiguous = filtered.ambiguous
            // falls back to the unfiltered series when too few intervals survive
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

        // checks that the number of detected peaks matches the rate the intervals imply
        val consistency = HrvMetrics.detectionConsistency(
            beatCount = detection.peakIndices.size,
            durationMs = snapshot.endMs - snapshot.startMs,
            rrIntervalsMs = intervals
        )

        val sdnn = HrvMetrics.sdnn(intervals)
        val weights = MotionConfidence.weightsFor(motion, consistency, rmssd, sdnn, motionConfig)

        /*
         * The same standard the baseline was built to. Calibration discards windows whose
         * detection-quality weight (consistency × interval plausibility) falls below the
         * shared gate and medians the survivors; until now the session published every raw
         * window regardless, so live figures were judged against a baseline made to a
         * stricter standard than they were. A failing window republishes the last trusted
         * figures, flagged held — never silently, never as a fresh measurement. The median
         * over recent trusted windows mirrors calibration's median and trades ~5 s of RMSSD
         * latency for immunity to single-window residue.
         */
        val hrvQuality = weights.hrvFromQuality
        /*
         * The survivor count is part of the gate, not just the quality terms.
         *
         * Found live on 2026-09-02 with an angry (isometrically tense) subject: detection
         * collapsed, the Malik filter rejected the majority of intervals, and windows with one
         * or two survivors still passed here — their consistency was tolerable and the ratio
         * term is skipped on a degenerate series. RMSSD computed over two intervals is 0.0 or
         * a coin toss; published as trusted it poisoned the held median, and against a
         * baseline of 50 an RMSSD of 0 reads as a 100% drop — an anxiety index of 1.0 with an
         * alert-eligible weight. Too few survivors is corruption's signature, and the window
         * holds like any other bad one.
         */
        val hrvTrusted =
            hrvQuality >= MotionConfig.WINDOW_QUALITY_MIN &&
                detection.hasUsableBeats &&
                intervals.size >= PpgBeatDetector.MIN_INTERVALS_FOR_HRV
        val published: TrustedHrv
        val hrvHeld: Boolean
        if (hrvTrusted) {
            trustedRmssd.addLast(rmssd)
            while (trustedRmssd.size > RMSSD_MEDIAN_WINDOWS) trustedRmssd.removeFirst()
            published = TrustedHrv(
                rmssd = median(trustedRmssd),
                sdnn = sdnn,
                pnn50 = HrvMetrics.pnn50(detection.series),
                meanRr = HrvMetrics.meanRr(intervals)
            )
            lastTrustedHrv = published
            hrvHeld = false
        } else {
            val held = lastTrustedHrv
            if (held != null) {
                published = held
                hrvHeld = true
            } else {
                // Nothing trusted yet this session: the raw figures go out, but marked
                // unreliable by their own hrvQuality — shaded on the console, barred from
                // alerts, excluded from the report's statistics.
                published = TrustedHrv(
                    rmssd = rmssd,
                    sdnn = sdnn,
                    pnn50 = HrvMetrics.pnn50(detection.series),
                    meanRr = HrvMetrics.meanRr(intervals)
                )
                hrvHeld = false
            }
        }

        // motion level lets the estimator interpolate its baselines between the calibrated
        // still and moving anchors; it is fed the published (gated) RMSSD so the estimate
        // and the chart never disagree about what the HRV figure was
        val estimate =
            anxietyEstimator?.update(published.rmssd, hr, weights, motion?.motionLevel)

        recordMalikEffect(detection, motion, consistency, weights)
        logWindow(snapshot, motion, detection, consistency, rmssd, sdnn, weights)

        val sample = BiometricSample(
            timestampMs = snapshot.endMs,
            hr = hr,
            rmssd = published.rmssd,
            pnn50 = published.pnn50,
            sdnn = published.sdnn,
            meanRr = published.meanRr,
            anxietyIndex = estimate?.smoothed?.toFloat()
                ?: HrvMetrics.anxietyIndex(published.rmssd, profile.baselineRmssd),
            anxietyFromHrv = estimate?.fromHrv?.toFloat()
                ?: HrvMetrics.anxietyIndex(published.rmssd, profile.baselineRmssd),
            anxietyFromHr = estimate?.fromHr?.toFloat() ?: 0f,
            confidence = weights.confidence.toFloat(),
            motionLevel = motion?.motionLevel,
            activeFraction = motion?.activeFraction,
            alertLevel = AlertLevel.NONE,
            signalQuality = detection.signalQuality,
            beatCount = intervals.size,
            hrvQuality = hrvQuality.toFloat(),
            hrvHeld = hrvHeld
        )

        // alerts require a trusted HRV weight; heart rate alone cannot tell exertion
        // from anxiety. Figures published raw because nothing trusted exists yet this
        // session carry no alert authority at all - only trusted windows and holds of
        // trusted windows may feed the gate.
        val alertWeight = if (hrvTrusted || hrvHeld) weights.hrv else 0.0
        val alerts = evaluator?.evaluate(sample, alertWeight).orEmpty()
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

    /** One line per window with motion, consistency, interval counts and RMSSD together, so
     * detection quality can be plotted against motion from single log lines*/
    private fun logWindow(
        snapshot: PpgWindow.Snapshot,
        motion: MotionScore?,
        detection: PpgBeatDetector.Result,
        consistency: Double,
        rmssd: Double,
        sdnn: Double,
        weights: MotionWeights
    ) {
        // before and after the artefact filter on the same line
        val before = detection.intervalsBeforeMalik
        Log.i(
            TAG,
            ("window t=${snapshot.endMs} motion=%s cadence=%s consistency=%.3f " +
                "iv_pre=%d rejected=%d iv=%d " +
                "rmssd_pre=%.1f sdnn_pre=%.1f rmssd=%.1f sdnn=%.1f " +
                "w_motion=%.2f w_consistency=%.2f w_ratio=%.2f w_hrv=%.2f w_hr=%.2f").format(
                motion?.let { "%.4f".format(it.motionLevel) } ?: "n/a",
                // distinguishes "no rhythm in the movement" from "rhythm found, nothing locked"
                motion?.cadenceHz?.let { "%.2fHz".format(it) } ?: "none",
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

    /** Counts how many still windows the alert gate would have rejected with and without the
     * artefact filter, so the filter's effect is measurable from a session log*/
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

    /** The alignment check, reported once per session: both spans and both sample counts, so
     * the PPG/accel alignment can be confirmed from a single device run*/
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
        Log.i(
            TAG,
            ("Motion alignment: ppg=${snapshot.green.size} samples over ${ppgSpan}ms " +
                "at ${snapshot.samplingHz}Hz (period %.1fms), accel=${motion.sampleCount} " +
                "samples over ${motion.spanMs}ms at %.1fHz. A healthy capture has accel " +
                "covering the full PPG span.").format(ppgPeriodMs, accelHz)
        )

        // peak and active fraction only; the weights are already on every window line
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
        const val CMD_START = "START"
        const val CMD_PAUSE = "PAUSE"
        const val CMD_RESUME = "RESUME"
        const val CMD_STOP = "STOP"

        /** How often the rolling window is re-analysed*/
        const val ANALYSIS_INTERVAL_MS = 1_000L

        /** Published RMSSD is the median of this many recent gate-passing windows (~5 s at
         * the analysis cadence) — the session-time counterpart of calibration's median*/
        const val RMSSD_MEDIAN_WINDOWS = 5

        /** Two minutes: PPG samples at 25 Hz and is noisy, so many beats are needed for the
         * windowed medians to settle*/
        const val CALIBRATION_SECONDS = 120

        /** Below this the wrist counts as still for the artefact-filter diagnostic*/
        const val STILL_MOTION_G = 0.02

        const val MIN_PPG_HZ = 10
        const val MAX_PPG_HZ = 100

        /** Roughly ten seconds of green channel at 25 Hz, for the live waveform*/
        const val WAVEFORM_SAMPLES = 250
    }
}

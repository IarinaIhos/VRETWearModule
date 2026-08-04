package com.iarinaihos.vret.domain.repository

import android.util.Log
import com.iarinaihos.vret.data.channel.MobileChannelDataSource
import com.iarinaihos.vret.data.dto.WatchJson
import com.iarinaihos.vret.data.message.MessageDataSource
import com.iarinaihos.vret.domain.analysis.AlertEvaluator
import com.iarinaihos.vret.domain.analysis.HrvMetrics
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
    private var evaluator: AlertEvaluator? = null
    private var summaryBuilder: SessionSummaryBuilder? = null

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

    override suspend fun beginCalibration() {
        transitionLock.withLock {
            if (_sessionPhase.value == SessionPhase.CALIBRATING) return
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
            calibrationRepository.reset()
            _sensorError.value = null
            _sessionPhase.value = SessionPhase.CALIBRATING

            calibrationJob = scope.launch { runPpgCalibration(nodeId) }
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
    private suspend fun runPpgCalibration(nodeId: String) {
        val green = mutableListOf<Int>()
        val status = mutableListOf<Int>()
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

        try {
            messageDataSource.sendCommand(nodeId, CMD_START)
            for (remaining in CALIBRATION_SECONDS - 1 downTo 0) {
                delay(1_000)
                _calibrationSecondsRemaining.value = remaining
            }
            collector.cancelAndJoin()
            messageDataSource.sendCommand(nodeId, CMD_STOP)

            val samples = bufferLock.withLock { green.toList() }
            val statuses = bufferLock.withLock { status.toList() }
            // Derived from real arrival times rather than assumed, so a throttled or delayed
            // stream does not silently distort every interval.
            val spanMs = (lastMs - firstMs).coerceAtLeast(1L)
            val effectiveHz = ((samples.size - 1) * 1000.0 / spanMs).roundToInt()
                .coerceIn(MIN_PPG_HZ, MAX_PPG_HZ)

            Log.i(
                TAG,
                "PPG calibration captured ${samples.size} samples over ${spanMs / 1000}s " +
                    "(~$effectiveHz Hz)"
            )

            val ok = calibrationRepository.computeFromPpg(samples, statuses, effectiveHz)
            _sessionPhase.value = if (ok) SessionPhase.READY else SessionPhase.ERROR
            if (!ok) {
                _sensorError.value =
                    "Could not find a stable pulse. Wear the watch snugly and stay still."
            }
        } catch (e: CancellationException) {
            collector.cancel()
            throw e
        } catch (e: Exception) {
            collector.cancelAndJoin()
            fail("Calibration failed: ${e.message}")
        }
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
            _latestSample.value = null
            // Thresholds come from this patient's own baseline, so the evaluator is rebuilt
            // per session rather than reused across patients.
            evaluator = AlertEvaluator(profile)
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
        val snapshot = windowLock.withLock { ppgWindow.snapshot() }
        if (!snapshot.isAnalysable) return
        val profile = calibrationRepository.calibrationProfile.value ?: return

        val detection = PpgBeatDetector.detect(
            green = snapshot.green,
            greenStatus = snapshot.greenStatus,
            samplingHz = snapshot.samplingHz
        )

        val intervals = detection.rrIntervalsMs
        val rmssd = HrvMetrics.rmssd(intervals)
        val sample = BiometricSample(
            timestampMs = snapshot.endMs,
            hr = HrvMetrics.heartRate(intervals),
            rmssd = rmssd,
            pnn50 = HrvMetrics.pnn50(intervals),
            sdnn = HrvMetrics.sdnn(intervals),
            meanRr = HrvMetrics.meanRr(intervals),
            anxietyIndex = HrvMetrics.anxietyIndex(rmssd, profile.baselineRmssd),
            alertLevel = AlertLevel.NONE,
            signalQuality = detection.signalQuality,
            beatCount = intervals.size
        )

        val alerts = evaluator?.evaluate(sample).orEmpty()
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

        const val MIN_PPG_HZ = 10
        const val MAX_PPG_HZ = 100

        /** Roughly ten seconds of green channel at 25 Hz, for the live waveform. */
        const val WAVEFORM_SAMPLES = 250
    }
}

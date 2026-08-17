package com.iarinaihos.vret.domain.analysis

/**
 * Every tunable in the motion-weighting path, in one declaration.
 *
 * A value class rather than a set of top-level constants because the thresholds are meant to be
 * *derived per patient* from calibration, not compiled in. The defaults here are provisional
 * starting points that let the pipeline run before any calibration has produced better ones —
 * they are not claims about what the right values are.
 *
 * Everything motion-related is expressed in **g**, never in raw sensor counts. Counts are
 * device-specific, so a threshold written in them would silently mean something different on
 * another watch; g is comparable across devices and against the literature.
 */
data class MotionConfig(
    /**
     * Sensor counts corresponding to one g.
     *
     * The one value that genuinely cannot be guessed. The Samsung SDK reports accelerometer
     * axes as raw integers whose scale differs by device, so this must be read off a still
     * wrist — `SamsungSensorDataSource.diagnoseAccelKeys` logs exactly that magnitude once per
     * session for the purpose. If it is wrong, every motion figure is wrong by the same factor
     * and the weights will be uniformly too high or too low.
     */
    val gravityCounts: Double = GRAVITY_COUNTS,

    /**
     * Motion below which a sample counts as "not moving", in g.
     *
     * The still-wrist noise floor. Set from calibration Phase A (a high percentile of the
     * resting motion) rather than assumed, because it includes this particular sensor's noise
     * as well as the patient's own micro-movement.
     */
    val mFloor: Double = M_FLOOR,

    /** Motion up to which HRV is fully trusted, in g. */
    val motionLowHrv: Double = MOTION_LOW_HRV,

    /** Motion at or above which HRV is not trusted at all, in g. */
    val motionHighHrv: Double = MOTION_HIGH_HRV,

    /**
     * Heart rate tolerates movement considerably better than HRV: recovering an average rate
     * survives a few corrupted beats, whereas beat-to-beat *timing* does not. Its thresholds
     * are therefore looser, which is what makes the estimate lean on HR automatically as
     * movement rises — no branching required, the weights do it.
     */
    val motionLowHr: Double = MOTION_LOW_HR,
    val motionHighHr: Double = MOTION_HIGH_HR,

    /**
     * Detection consistency at or better than which beat recovery is fully trusted.
     *
     * Expressed as a deviation from 1.0, because the measure errs in both directions and both
     * mean trouble — see [QUALITY_DEVIATION_ZERO].
     */
    val qualityDeviationFull: Double = QUALITY_DEVIATION_FULL,

    /** Deviation at or beyond which detection is not trusted at all. */
    val qualityDeviationZero: Double = QUALITY_DEVIATION_ZERO,

    /** RMSSD/SDNN ratio up to which interval timing is fully trusted. */
    val ratioLow: Double = RATIO_LOW,

    /** Ratio at or beyond which interval timing is not trusted at all. */
    val ratioHigh: Double = RATIO_HIGH,

    /** Below this SDNN the ratio is numerically meaningless and is not applied. */
    val sdnnMinForRatio: Double = SDNN_MIN_FOR_RATIO,

    /**
     * HRV confidence below which an alert may not be raised or escalated.
     *
     * Gated on the HRV weight specifically, never on the HR weight. Heart rate stays trusted
     * through movement that destroys beat timing — which is exactly the situation where a rise
     * cannot be attributed to anxiety, because physical exertion raises it identically. Only the
     * HRV terms can tell those apart, so only their confidence may authorise an alert.
     */
    val wHrvAlertMin: Double = W_HRV_ALERT_MIN,

    /** Window of recent readings the persistence rule looks back over. */
    val alertPersistN: Int = ALERT_PERSIST_N,

    /** How many of those must breach before an alert fires. */
    val alertPersistM: Int = ALERT_PERSIST_M,

    /** How long an alert may be held through low confidence before it is downgraded. */
    val alertMaxHoldMs: Long = ALERT_MAX_HOLD_MS,

    /** EMA constant for the anxiety estimate, before confidence scaling. */
    val smoothingAlpha: Double = SMOOTHING_ALPHA
) {
    init {
        require(gravityCounts > 0.0) { "gravityCounts must be positive" }
        require(motionHighHrv > motionLowHrv) { "HRV motion band must be non-degenerate" }
        require(motionHighHr > motionLowHr) { "HR motion band must be non-degenerate" }
        require(qualityDeviationZero > qualityDeviationFull) {
            "detection-quality band must be non-degenerate"
        }
        require(ratioHigh > ratioLow) { "interval-timing ratio band must be non-degenerate" }
        require(alertPersistM in 1..alertPersistN) {
            "persistence needs M within 1..N"
        }
        require(smoothingAlpha in 0.0..1.0) { "smoothingAlpha must be a fraction" }
    }

    companion object {
        /**
         * Nominal accelerometer rate. Metadata only — like the PPG rate, the effective rate is
         * derived from real packet timestamps, because a nominal figure silently lies whenever
         * the sensor delays or drops a batch.
         */
        const val ACC_SAMPLE_HZ = 25

        /** Matches `PpgWindow.DEFAULT_WINDOW_MS`; motion must describe the same span. */
        const val WINDOW_SECONDS = 30

        /** Matches `SessionRepositoryImpl.ANALYSIS_INTERVAL_MS`. */
        const val WINDOW_STRIDE_SECONDS = 1

        /**
         * Measured on SM-R920, 2026-08-14, over three orientations at 25 Hz:
         *
         * ```
         * flat     magnitude 4190.6  (z = 4187.5)   sd 15.4
         * edge     magnitude 4142.8  (x = 4100.3)   sd 19.0
         * upright  magnitude 4088.8  (y = -4083.8)  sd 26.6
         * ```
         *
         * Their mean, so worst-case orientation error is ±1.25% rather than the 2.5% that
         * picking any single orientation would allow.
         *
         * Deliberately **not** 4096, the nominal ±8 g 16-bit scale this part is evidently built
         * on. Motion is `|magnitude / gravityCounts − 1|`, so a reference 2.3% below the
         * measured resting magnitude would make a perfectly still watch report 0.023 g — above
         * [M_FLOOR], marking every still window as active. The measured value is what makes
         * rest read zero, which is the only reason to measure it at all.
         *
         * Re-measure with the `ACCEL` debug command if the watch is replaced.
         */
        const val GRAVITY_COUNTS = 4_141.0

        /**
         * Above the sensor's own noise, and above the orientation error.
         *
         * A still watch on a table showed sd ≈ 0.004 g, and the ±1.25% spread across
         * orientations puts a further ≈ 0.0125 g of apparent motion on a wrist held one way
         * versus another. This sits above both, but not by much — which is precisely why
         * calibration Phase A measures it per patient, on the wrist, in the posture the session
         * will use, where both terms are already baked into the reading.
         */
        const val M_FLOOR = 0.02

        /*
         * HRV drops out well before HR does.
         *
         * Checked against measurements on SM-R920, worn, 2026-08-14:
         *
         *   seated, still          0.006 g   (peak 0.010-0.016 g, 4% above M_FLOOR)
         *   vigorous arm waving    ~0.10 g   with spikes above
         *
         * which the bands below turn into w_hrv = 1.00 / 0.22 and w_hr = 1.00 / 0.93. That is
         * the behaviour intended: at the moving extreme the beat-to-beat term has all but gone
         * while the rate term is still nearly fully trusted, so the estimate leans on heart
         * rate without any branch deciding that it should.
         *
         * The 5x margin between rest and MOTION_LOW_HRV is what keeps an ordinary still session
         * fully trusted rather than perpetually hedged. The middle of the range - shifting in a
         * chair, reaching - has not been measured yet and is where these are least justified.
         *
         * Provisional only in the sense that they are not yet per-patient; the calibration work
         * replaces them with values derived from that patient's own two phases.
         */
        const val MOTION_LOW_HRV = 0.03

        /*
         * Confirmed against the motion-staircase test (SM-R920, 2026-08-14) rather than guessed.
         * Detection consistency against motion, from the per-window log:
         *
         *   0.071 g  1.016   intervals 34     intact
         *   0.078 g  0.882   intervals 25     mild degradation begins
         *   0.101 g  0.836   intervals 23
         *   0.141 g  0.862   intervals 23     last partly-usable step
         *   0.167 g  0.657   intervals 17     collapse
         *   0.186 g  0.593   intervals 10
         *
         * Zeroing at 0.12 lands just before the collapse, inside the mildly-degraded band that
         * the consistency term of w_quality already discounts. Raising it to the collapse point
         * would trust windows the detector demonstrably cannot read. This is a *detector*
         * property, not a patient property — per-patient calibration may tighten the low end of
         * the band but must never raise this ceiling.
         */
        const val MOTION_HIGH_HRV = 0.12

        const val MOTION_LOW_HR = 0.08
        const val MOTION_HIGH_HR = 0.35

        /*
         * Detection-quality band, as a deviation of the consistency ratio from 1.0.
         *
         * Anchored on the existing calibration gate: `HrvMetrics.MIN_DETECTION_CONSISTENCY` is
         * 0.80, i.e. a deviation of 0.20, and rejects a baseline outright. These bracket it — a
         * window at that same 0.20 deviation scores about 0.6 rather than being thrown away,
         * which is the whole difference between this scheme and the calibration gate.
         *
         * Provisional in the same sense as the motion bands: the staircase test is what places
         * them at the real failure knee.
         */
        const val QUALITY_DEVIATION_FULL = 0.10
        const val QUALITY_DEVIATION_ZERO = 0.35

        /*
         * Interval-timing band, on the RMSSD/SDNN ratio.
         *
         * A genuine resting rhythm has SDNN at or above RMSSD, so the ratio sits at or below
         * 1.0. A series alternating between two interval lengths — what the detector produces
         * when it takes the systolic peak on one beat and the dicrotic notch on the next — gives
         * RMSSD of roughly twice SDNN.
         *
         * Provisional. Placed to leave headroom above 1.0 for genuinely high vagal tone, where
         * RMSSD can approach or slightly exceed SDNN without anything being wrong, while
         * reaching zero well below the ratio of 2 that pure alternation implies. Tune against
         * clean recordings, ideally against a chest strap.
         */
        const val RATIO_LOW = 1.1
        const val RATIO_HIGH = 1.5

        /**
         * Below a few milliseconds of total variability the rhythm is essentially flat, and the
         * ratio becomes a division by noise rather than a measurement. The term is skipped
         * there rather than allowed to swing wildly.
         */
        const val SDNN_MIN_FOR_RATIO = 5.0

        /*
         * Malik's artefact rule, on the interval series.
         *
         * Two intervals either side is enough to establish what "local" looks like at a resting
         * rate without the neighbourhood spanning a genuine rate change, and 20% is Malik's
         * standard figure. Both are provisional until tuned against calibration data.
         */
        const val MALIK_NEIGHBOURS = 2
        const val MALIK_THRESHOLD = 0.20

        /*
         * Alert gating.
         *
         * W_HRV_ALERT_MIN is halfway: an alert should need a window whose beat timing is more
         * trusted than not. ALERT_PERSIST is 3-of-5, about five seconds at the 1 Hz cadence,
         * which rejects a single-window blip without delaying a real escalation to the point of
         * uselessness. ALERT_MAX_HOLD_MS is two window lengths — long enough to ride out a
         * patient shifting in their seat, short enough that a stale alert cannot outlive the
         * evidence for it by much.
         *
         * All four are provisional and want checking against recorded sessions.
         */
        const val W_HRV_ALERT_MIN = 0.5
        const val ALERT_PERSIST_N = 5
        const val ALERT_PERSIST_M = 3
        const val ALERT_MAX_HOLD_MS = 60_000L

        /*
         * Cadence rejection (accelerometer-informed peak filtering, HR path only).
         *
         * An interval within CADENCE_TOLERANCE of the step period (or the stride period, its
         * double) counts as cadence-locked. If at least CADENCE_AMBIGUOUS_FRACTION of a window's
         * intervals are locked, nothing is rejected: the heart may genuinely be beating at the
         * cadence — common at a brisk walk — and "most of your beats are artefact" is not a
         * claim this filter is entitled to make. CADENCE_MIN_AUTOCORR is how periodic the motion
         * must be before a cadence is believed at all.
         */
        const val CADENCE_TOLERANCE = 0.08
        const val CADENCE_AMBIGUOUS_FRACTION = 0.5
        const val CADENCE_MIN_AUTOCORR = 0.4
        const val MIN_CADENCE_HZ = 0.7
        const val MAX_CADENCE_HZ = 3.5

        /**
         * Derives this patient's motion bands from their own two calibration phases.
         *
         * Heuristics, stated as such:
         *  - `mFloor` is Phase A's 95th percentile — the patient's real still-wrist level, which
         *    folds in both sensor noise and their personal micro-movement.
         *  - the HRV low band starts at three times that floor, clamped to a sane range, so a
         *    naturally fidgety patient is not permanently half-trusted.
         *  - the HRV *high* band is never raised: it is the detector's measured failure point,
         *    a device property that a patient's walking style cannot improve.
         *  - the HR band is anchored to Phase B's measured walking level when one exists, so
         *    "moving as much as they did while calm" leaves heart rate trusted.
         */
        fun fromCalibration(
            cal: com.iarinaihos.vret.domain.model.MotionCalibration,
            base: MotionConfig = MotionConfig()
        ): MotionConfig {
            val lowHrv = (3.0 * cal.mFloorG).coerceIn(0.02, 0.05)
            val highHrv = maxOf(base.motionHighHrv, lowHrv + 0.04)

            val highHr = cal.movingLevelG
                ?.let { (it * 1.4).coerceIn(0.25, 0.60) }
                ?: base.motionHighHr
            val lowHr = (highHr * 0.25).coerceAtLeast(lowHrv + 0.02)

            return base.copy(
                mFloor = cal.mFloorG.coerceAtLeast(0.005),
                motionLowHrv = lowHrv,
                motionHighHrv = highHrv,
                motionLowHr = lowHr,
                motionHighHr = highHr
            )
        }

        const val SMOOTHING_ALPHA = 0.3
    }
}

package com.iarinaihos.vret.domain.analysis

/** Every tunable in the motion-weighting path. Defaults are provisional; calibration derives
 * per-patient values. All motion values are expressed in g, never in raw sensor counts*/
data class MotionConfig(
    /** Sensor counts corresponding to one g; measured on the device, see GRAVITY_COUNTS*/
    val gravityCounts: Double = GRAVITY_COUNTS,

    /** Motion below which a sample counts as not moving, in g; set from calibration Phase A*/
    val mFloor: Double = M_FLOOR,

    /** Motion up to which HRV is fully trusted, in g*/
    val motionLowHrv: Double = MOTION_LOW_HRV,

    /** Motion at or above which HRV is not trusted at all, in g*/
    val motionHighHrv: Double = MOTION_HIGH_HRV,

    /** HR band; looser than the HRV band*/
    val motionLowHr: Double = MOTION_LOW_HR,
    val motionHighHr: Double = MOTION_HIGH_HR,

    /** Consistency deviation from 1.0 at or below which detection is fully trusted*/
    val qualityDeviationFull: Double = QUALITY_DEVIATION_FULL,

    /** Deviation at or beyond which detection is not trusted at all*/
    val qualityDeviationZero: Double = QUALITY_DEVIATION_ZERO,

    /** RMSSD/SDNN ratio up to which interval timing is fully trusted*/
    val ratioLow: Double = RATIO_LOW,

    /** Ratio at or beyond which interval timing is not trusted at all*/
    val ratioHigh: Double = RATIO_HIGH,

    /** Below this SDNN the ratio term is not applied*/
    val sdnnMinForRatio: Double = SDNN_MIN_FOR_RATIO,

    /** HRV weight below which an alert may not be raised or escalated*/
    val wHrvAlertMin: Double = W_HRV_ALERT_MIN,

    /** Window of recent readings the persistence rule looks back over*/
    val alertPersistN: Int = ALERT_PERSIST_N,

    /** How many of those must breach before an alert fires*/
    val alertPersistM: Int = ALERT_PERSIST_M,

    /** How long an alert may be held through low confidence before it is downgraded*/
    val alertMaxHoldMs: Long = ALERT_MAX_HOLD_MS,

    /** EMA constant for the anxiety estimate, before confidence scaling*/
    val smoothingAlpha: Double = SMOOTHING_ALPHA,

    /** Fusion priors: how much each term counts when both are fully trusted. HRV above HR
     * because RMSSD is the primary construct and HR the corroboration - an equal average let
     * an indifferent heart rate halve a genuine vagal response (measured 2026-09-02: a 39%
     * RMSSD drop under an objective stressor fused to 0.21 and fired nothing)*/
    val hrvPrior: Double = HRV_PRIOR,
    val hrPrior: Double = HR_PRIOR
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
        require(hrvPrior > 0.0 && hrPrior > 0.0) { "fusion priors must be positive" }
    }

    companion object {
        /** Nominal accelerometer rate; metadata only, the effective rate is derived from
         * packet timestamps*/
        const val ACC_SAMPLE_HZ = 25

        /** Matches PpgWindow.DEFAULT_WINDOW_MS. 15 s rather than the earlier 30 s: RMSSD is
         * built from successive differences and remains defensible over ultra-short windows,
         * and halving the window roughly halves the time a response needs to dominate it.
         * Calibration uses the same constant, so baseline and live figures stay the same
         * estimator. Changing this invalidates stored baselines and the measured false-alarm
         * protocols*/
        const val WINDOW_SECONDS = 15

        /** Matches SessionRepositoryImpl.ANALYSIS_INTERVAL_MS*/
        const val WINDOW_STRIDE_SECONDS = 1

        /** Measured on SM-R920 (2026-08-14): mean magnitude over three orientations
         * (flat 4190.6, edge 4142.8, upright 4088.8), worst-case orientation error 1.25%.
         * Re-measure with the ACCEL debug command if the watch is replaced*/
        const val GRAVITY_COUNTS = 4_141.0

        /** Above the sensor noise (sd = 0.004 g still) and the orientation error;
         * calibration Phase A replaces it per patient*/
        const val M_FLOOR = 0.02

        /** Measured levels on SM-R920 worn: seated still 0.006 g, vigorous arm waving
         * ~0.10 g*/
        const val MOTION_LOW_HRV = 0.03

        /** Set just before the measured detection collapse (consistency staircase on SM-R920:
         * intact at 0.071 g, degraded from 0.078 g, collapsed at 0.167 g). A detector
         * property; per-patient calibration never raises it*/
        const val MOTION_HIGH_HRV = 0.12

        const val MOTION_LOW_HR = 0.08
        const val MOTION_HIGH_HR = 0.35

        /** Detection-quality band as deviation of the consistency ratio from 1.0; brackets
         * the 0.20 deviation of the calibration gate*/
        const val QUALITY_DEVIATION_FULL = 0.10
        const val QUALITY_DEVIATION_ZERO = 0.35

        /** Interval-timing band on the RMSSD/SDNN ratio; peak/notch alternation gives a
         * ratio near 2*/
        const val RATIO_LOW = 1.1
        const val RATIO_HIGH = 1.5

        /** Below this SDNN the ratio term is skipped*/
        const val SDNN_MIN_FOR_RATIO = 5.0

        /** Malik's rule: two neighbours either side, 20% threshold*/
        const val MALIK_NEIGHBOURS = 2
        const val MALIK_THRESHOLD = 0.20

        /**
         * Detection-quality floor a window must clear for its HRV figures to be believed —
         * the SAME gate for calibration and session. Calibration medians only windows above
         * it; a session window below it holds the last trusted figure instead of publishing.
         * One constant on purpose: the session must never be judged against a baseline built
         * to a stricter standard than the live figures are.
         */
        const val WINDOW_QUALITY_MIN = 0.5

        /** Alert gating: 3-of-5 persistence (~5 s at 1 Hz) and a 60 s maximum hold*/
        const val W_HRV_ALERT_MIN = 0.5
        const val ALERT_PERSIST_N = 5
        const val ALERT_PERSIST_M = 3
        const val ALERT_MAX_HOLD_MS = 60_000L

        /** Cadence rejection: intervals within the tolerance of the step, stride or double
         * stride period count as locked; at or above the ambiguous fraction nothing is
         * rejected*/
        const val CADENCE_TOLERANCE = 0.08
        const val CADENCE_AMBIGUOUS_FRACTION = 0.5
        const val CADENCE_MIN_AUTOCORR = 0.4
        const val MIN_CADENCE_HZ = 0.7
        const val MAX_CADENCE_HZ = 3.5

        /** Derives per-patient motion bands from the two calibration phases: mFloor is
         * Phase A's 95th percentile, the HRV low band is 3x the floor clamped 0.02-0.05 g,
         * the HRV high band is never raised, and the HR band is anchored to Phase B's
         * walking level (x1.4, clamped 0.25-0.60 g)*/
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

        /** Fusion priors (see the field docs). With HRV absent the priors cancel and HR takes
         * over fully; with both present, a calm trusted RMSSD is allowed to discount an HR
         * rise (the attribution argument) but a calm HR only mutes - never halves - a real
         * RMSSD drop. 0.7/0.3 keeps a pure-HRV response at 70% of its own magnitude*/
        const val HRV_PRIOR = 0.7
        const val HR_PRIOR = 0.3
    }
}

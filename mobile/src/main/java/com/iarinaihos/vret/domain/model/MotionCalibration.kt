package com.iarinaihos.vret.domain.model

/**
 * What calibration learned about this patient's movement, alongside the HRV baseline.
 *
 * Two phases produce it. Phase A — the existing seated capture — contributes the still-wrist
 * figures: the noise floor and the typical resting motion level. Phase B — a new capture taken
 * standing or walking slowly, guided by the specialist, while the patient is still calm —
 * contributes the moving figures and, critically, the *activity-matched* HRV baseline: what this
 * patient's variability looks like when they are upright and moving but not anxious.
 *
 * Phase B exists because posture and movement genuinely change HRV. A baseline captured seated
 * and compared against readings taken standing manufactures an apparent RMSSD drop that is
 * orthostatics, not anxiety — which is exactly the spike observed at every session start before
 * this existed.
 */
data class MotionCalibration(
    /** Still-wrist noise floor in g — the 95th percentile of Phase A motion. */
    val mFloorG: Double,
    /** Mean motion during the seated capture, in g. */
    val stillLevelG: Double,
    /** Mean motion during the moving capture, in g. Null until Phase B has run. */
    val movingLevelG: Double? = null,
    /** The activity-matched baseline from Phase B. Null until Phase B has run. */
    val movingProfile: CalibrationProfile? = null,
    /**
     * `(RMSSD_B − RMSSD_A) / RMSSD_A × 100` — how far this patient's variability moves between
     * sitting still and walking calmly.
     *
     * A reporting figure, never a correction term. It quantifies the artefact so a reader of the
     * record can judge how much of any session-start change is posture; nothing downstream
     * subtracts it from anything.
     */
    val artefactPercent: Double? = null
) {
    val hasMovingBaseline: Boolean get() = movingProfile != null
}

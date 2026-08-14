/**
 * Biometric entities, mirroring the Kotlin domain models the phone computes from.
 *
 * This file imports nothing, by design. It has no idea Firebase exists — the shapes Firestore
 * and the Realtime Database actually store use short field names (`t`, `quality`, `beats`) and
 * are translated in the infrastructure layer. Keeping that translation at the boundary is what
 * lets the storage change without the application layer noticing.
 */

export const ALERT_LEVELS = ['NONE', 'ELEVATED', 'HIGH'] as const
export type AlertLevel = (typeof ALERT_LEVELS)[number]

export const ALERT_METRICS = ['RMSSD', 'HEART_RATE', 'PNN50', 'ANXIETY_INDEX'] as const
export type AlertMetric = (typeof ALERT_METRICS)[number]

export const THERAPIST_ACTIONS = [
  'DECREASE_INTENSITY',
  'PAUSE_SESSION',
  'STOP_SESSION'
] as const
export type TherapistAction = (typeof THERAPIST_ACTIONS)[number]

/** One computed reading over a window of PPG. */
export interface BiometricSample {
  readonly timestampMs: number
  readonly hr: number
  readonly rmssd: number
  readonly pnn50: number
  readonly sdnn: number
  readonly meanRr: number
  /**
   * The therapist-facing arousal estimate: HR and HRV fused by motion confidence, then
   * smoothed across windows. 0..1.
   */
  readonly anxietyIndex: number
  readonly alertLevel: AlertLevel
  /** Fraction of the window the sensor marked usable, 0..1. */
  readonly signalQuality: number
  readonly beatCount: number
  /**
   * How much this window's estimate can be believed, 0..1.
   *
   * One means a still wrist and a fully measured reading. Near zero means the wrist was moving
   * enough that beat-to-beat timing is unusable, so the estimate is being *held* from earlier
   * windows rather than measured now. The distinction has to reach the therapist: a held value
   * looks identical to a fresh one, and acting on a stale reading is the failure this exists to
   * prevent.
   *
   * Defaults to fully trusted when absent, so recordings made before motion capture existed
   * still read correctly rather than appearing untrustworthy.
   */
  readonly confidence: number
  /**
   * Mean wrist motion during the window, in g above gravity, or null when the watch reported
   * none. Null is "unknown", never "still".
   */
  readonly motionLevel: number | null
  /**
   * Whether this reading is worth acting on.
   *
   * Decided by the phone and carried here rather than recomputed. The threshold is a clinical
   * judgement that belongs in one place; evaluating it again in TypeScript would mean two
   * implementations that can silently disagree about the same recording.
   */
  readonly isReliable: boolean
}

/**
 * A threshold breach. Carries the patient's own baseline alongside the reading, because a
 * number means nothing to the therapist without what it is being judged against.
 */
export interface Alert {
  readonly timestampMs: number
  readonly metric: AlertMetric
  readonly value: number
  readonly baseline: number
  readonly threshold: number
  readonly level: AlertLevel
  /** Ordered most-conservative-first, so the leading action can be surfaced by default. */
  readonly suggestedActions: readonly TherapistAction[]
  /**
   * True when this report was carried through a window whose beat timing could not be trusted,
   * rather than measured from one that could.
   *
   * The phone will not clear an alert on a reading it cannot attribute — a spike that began
   * before the patient moved must not be erased by the movement — so it holds it instead and
   * marks the reports made while holding. A held alert is a statement about the system's
   * unwillingness to withdraw a claim, not fresh evidence about the patient, and the two must
   * not read identically in the record.
   */
  readonly held: boolean
}

/**
 * How a reading should be read, given how much motion was corrupting it.
 *
 * Three states rather than a raw percentage, because the therapist's decision is categorical:
 * act on this number, treat it with caution, or wait. A bare 0.37 requires them to remember
 * where the thresholds are, mid-session, while watching a patient.
 */
export type SignalTrust = 'measured' | 'partial' | 'held'

export function trustOf(confidence: number): SignalTrust {
  if (confidence >= MEASURED_ABOVE) return 'measured'
  if (confidence >= PARTIAL_ABOVE) return 'partial'
  return 'held'
}

/** Enough of the window was still that the reading stands on its own. */
const MEASURED_ABOVE = 0.66

/**
 * Below this the estimate is essentially carried over from earlier windows — the fused value
 * barely moves, because the smoothing is scaled by this same confidence.
 */
const PARTIAL_ABOVE = 0.2

export const TRUST_LABELS: Readonly<Record<SignalTrust, string>> = {
  measured: 'Measured',
  partial: 'Movement — reduced confidence',
  held: 'Held — too much movement to measure'
}

/** Signed percentage change from baseline; negative means the metric fell. */
export function percentFromBaseline(alert: Alert): number {
  if (alert.baseline === 0) return 0
  return ((alert.value - alert.baseline) / alert.baseline) * 100
}

/**
 * The patient's resting baseline for one session.
 *
 * Derived from a resting PPG capture rather than ECG — the Galaxy Watch electrode is
 * unavailable in this deployment. `samplingHz` is the only place that difference is visible,
 * which is why it is recorded.
 */
export interface CalibrationProfile {
  readonly baselineRmssd: number
  readonly baselineMeanRr: number
  readonly baselinePnn50: number
  readonly baselineSdnn: number
  readonly baselineHr: number
  readonly beatCount: number
  readonly samplingHz: number
  readonly capturedAtMs: number
}

/** A slice of the raw PPG trace, as published on the live channel. */
export interface Waveform {
  readonly timestampMs: number
  readonly samplingHz: number
  readonly green: readonly number[]
}

export const METRIC_LABELS: Readonly<Record<AlertMetric, string>> = {
  RMSSD: 'RMSSD',
  HEART_RATE: 'Heart rate',
  PNN50: 'pNN50',
  ANXIETY_INDEX: 'Anxiety index'
}

export const ACTION_LABELS: Readonly<Record<TherapistAction, string>> = {
  DECREASE_INTENSITY: 'Decrease VR intensity',
  PAUSE_SESSION: 'Pause session',
  STOP_SESSION: 'Stop session'
}

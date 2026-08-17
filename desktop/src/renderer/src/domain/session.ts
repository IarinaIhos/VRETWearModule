import type {
  Alert,
  AlertLevel,
  AlertMetric,
  BiometricSample,
  CalibrationProfile
} from './biometrics'

/**
 * The session lifecycle, as stored in `sessions/{id}.status`.
 *
 * `ready` exists because calibration and the session cannot overlap: calibration holds a
 * tracker the continuous session trackers will not run alongside.
 */
export const SESSION_STATUSES = [
  'created',
  'calibrating',
  'ready',
  'active',
  'paused',
  'stopped',
  'aborted'
] as const
export type SessionStatus = (typeof SESSION_STATUSES)[number]

export interface SessionDevice {
  readonly watchModel: string
  readonly phoneModel: string
  readonly appVersion: string
}

/** How one metric behaved across a session, relative to the calibrated baseline. */
export interface MetricSummary {
  readonly metric: AlertMetric
  readonly baseline: number
  readonly minimum: number
  readonly mean: number
  readonly maximum: number
  /**
   * Largest movement away from baseline in the concerning direction, as a percentage. Signed so
   * it always reads as "this is how far the wrong way it went".
   */
  readonly worstDeviationPercent: number
}

export interface SessionSummary {
  readonly startedAtMs: number
  readonly endedAtMs: number
  readonly durationMs: number
  readonly sampleCount: number
  readonly reliableSampleCount: number
  /**
   * Share of readings that were trustworthy. A low figure means the session's conclusions rest
   * on a poor recording, which the therapist should see before reading anything else.
   */
  readonly dataCoverage: number
  readonly meanSignalQuality: number
  readonly peakAlertLevel: AlertLevel
  readonly totalAlerts: number
  readonly metrics: readonly MetricSummary[]
  readonly alertsByLevel: Readonly<Partial<Record<AlertLevel, number>>>
  readonly alertsByMetric: Readonly<Partial<Record<AlertMetric, number>>>
  readonly timeInLevelMs: Readonly<Partial<Record<AlertLevel, number>>>
}

export interface Session {
  readonly id: string
  readonly patientId: string
  readonly therapistId: string
  readonly status: SessionStatus
  readonly createdAtMs: number
  readonly updatedAtMs: number
  /** Stamped once, on the first transition into `active`; unchanged by pause and resume. */
  readonly startedAtMs: number | null
  readonly endedAtMs: number | null
  readonly baseline: CalibrationProfile | null
  /**
   * The activity-matched baseline from the optional movement calibration: what this patient's
   * variability looks like standing and walking calmly. Null when only the seated phase ran.
   */
  readonly movingBaseline: CalibrationProfile | null
  /**
   * How far RMSSD moves between sitting still and walking calmly, as a signed percentage.
   *
   * A per-patient finding, recorded so the reader of a report can judge how much of a
   * session-start change is posture rather than anxiety. Never used as a correction.
   */
  readonly movingArtefactPercent: number | null
  readonly summary: SessionSummary | null
  readonly device: SessionDevice | null
}

/**
 * A batch of readings as stored under `sessions/{id}/sampleChunks`.
 *
 * Batched at 30 seconds rather than written per reading: a 30 minute session becomes 60
 * documents instead of 1,800, so opening its history costs 60 reads rather than 1,800.
 */
export interface SampleChunk {
  readonly id: string
  readonly fromMs: number
  readonly toMs: number
  readonly samples: readonly BiometricSample[]
}

export interface SessionReport {
  readonly session: Session
  readonly samples: readonly BiometricSample[]
  readonly alerts: readonly Alert[]
}

export function isRunning(status: SessionStatus): boolean {
  return status === 'active' || status === 'paused'
}

export function isFinished(status: SessionStatus): boolean {
  return status === 'stopped' || status === 'aborted'
}

import { Timestamp, type DocumentData, type DocumentSnapshot } from 'firebase/firestore'

import {
  ALERT_LEVELS,
  ALERT_METRICS,
  THERAPIST_ACTIONS,
  type Alert,
  type AlertLevel,
  type AlertMetric,
  type BiometricSample,
  type CalibrationProfile,
  type TherapistAction
} from '@domain/biometrics'
import type { Patient, PatientClinical } from '@domain/clinic'
import {
  SESSION_STATUSES,
  type MetricSummary,
  type SampleChunk,
  type Session,
  type SessionDevice,
  type SessionStatus,
  type SessionSummary
} from '@domain/session'

/**
 * The translation layer between what Firebase stores and what the domain speaks.
 *
 * The stored documents use short field names — `t`, `quality`, `beats` — chosen because they
 * repeat thousands of times inside a sample chunk and the saving is real. That is a storage
 * concern, so it stops here: nothing above `infrastructure` ever sees them.
 *
 * Everything is read defensively. These documents are written by a different application, in a
 * different language, possibly an older version of it, so a missing or wrongly-typed field is a
 * situation to survive rather than a reason to throw.
 */

function num(value: unknown, fallback = 0): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback
}

function str(value: unknown, fallback = ''): string {
  return typeof value === 'string' ? value : fallback
}

function bool(value: unknown, fallback = false): boolean {
  return typeof value === 'boolean' ? value : fallback
}

function record(value: unknown): DocumentData | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as DocumentData)
    : null
}

/** Firestore Timestamps everywhere, but tolerate raw millis from any hand-edited document. */
export function millis(value: unknown): number {
  if (value instanceof Timestamp) return value.toMillis()
  if (typeof value === 'number' && Number.isFinite(value)) return value
  return 0
}

function millisOrNull(value: unknown): number | null {
  const parsed = millis(value)
  return parsed === 0 ? null : parsed
}

function oneOf<T extends string>(
  allowed: readonly T[],
  value: unknown,
  fallback: T
): T {
  return typeof value === 'string' && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : fallback
}

function countsBy<T extends string>(
  allowed: readonly T[],
  value: unknown
): Partial<Record<T, number>> {
  const source = record(value)
  if (source === null) return {}
  const result: Partial<Record<T, number>> = {}
  for (const key of allowed) {
    const count = source[key]
    if (typeof count === 'number') result[key] = count
  }
  return result
}

export function toPatient(snapshot: DocumentSnapshot): Patient {
  const data = snapshot.data() ?? {}
  const clinical = record(data['clinical']) ?? {}

  const patientClinical: PatientClinical = {
    phobiaType: str(clinical['phobiaType']),
    diagnosisNotes: str(clinical['diagnosisNotes']),
    treatmentGoals: str(clinical['treatmentGoals'])
  }

  return {
    id: snapshot.id,
    patientCode: str(data['patientCode'], snapshot.id),
    status: data['status'] === 'archived' ? 'archived' : 'active',
    clinical: patientClinical,
    createdAtMs: millis(data['createdAt']),
    updatedAtMs: millis(data['updatedAt'])
  }
}

function toCalibrationProfile(value: unknown): CalibrationProfile | null {
  const data = record(value)
  if (data === null) return null
  return {
    baselineRmssd: num(data['rmssd']),
    baselineMeanRr: num(data['meanRr']),
    baselinePnn50: num(data['pnn50']),
    baselineSdnn: num(data['sdnn']),
    baselineHr: num(data['hr']),
    beatCount: num(data['beatCount']),
    samplingHz: num(data['samplingHz']),
    capturedAtMs: millis(data['capturedAt'])
  }
}

function toMetricSummary(value: unknown): MetricSummary | null {
  const data = record(value)
  if (data === null) return null
  return {
    metric: oneOf<AlertMetric>(ALERT_METRICS, data['metric'], 'RMSSD'),
    baseline: num(data['baseline']),
    minimum: num(data['minimum']),
    mean: num(data['mean']),
    maximum: num(data['maximum']),
    worstDeviationPercent: num(data['worstDeviationPercent'])
  }
}

function toSessionSummary(value: unknown): SessionSummary | null {
  const data = record(value)
  if (data === null) return null

  const metrics = Array.isArray(data['metrics'])
    ? data['metrics'].map(toMetricSummary).filter((m): m is MetricSummary => m !== null)
    : []

  return {
    startedAtMs: num(data['startedAtMs']),
    endedAtMs: num(data['endedAtMs']),
    durationMs: num(data['durationMs']),
    sampleCount: num(data['sampleCount']),
    reliableSampleCount: num(data['reliableSampleCount']),
    dataCoverage: num(data['dataCoverage']),
    meanSignalQuality: num(data['meanSignalQuality']),
    peakAlertLevel: oneOf<AlertLevel>(ALERT_LEVELS, data['peakAlertLevel'], 'NONE'),
    totalAlerts: num(data['totalAlerts']),
    metrics,
    alertsByLevel: countsBy(ALERT_LEVELS, data['alertsByLevel']),
    alertsByMetric: countsBy(ALERT_METRICS, data['alertsByMetric']),
    timeInLevelMs: countsBy(ALERT_LEVELS, data['timeInLevelMs'])
  }
}

function toDevice(value: unknown): SessionDevice | null {
  const data = record(value)
  if (data === null) return null
  return {
    watchModel: str(data['watchModel'], 'unknown'),
    phoneModel: str(data['phoneModel'], 'unknown'),
    appVersion: str(data['appVersion'], 'unknown')
  }
}

export function toSession(snapshot: DocumentSnapshot): Session {
  const data = snapshot.data() ?? {}
  const motionCal = record(data['motionCalibration'])
  const artefact = motionCal?.['artefactPercent']
  return {
    id: snapshot.id,
    patientId: str(data['patientId']),
    therapistId: str(data['therapistId']),
    status: oneOf<SessionStatus>(SESSION_STATUSES, data['status'], 'created'),
    createdAtMs: millis(data['createdAt']),
    updatedAtMs: millis(data['updatedAt']),
    startedAtMs: millisOrNull(data['startedAt']),
    endedAtMs: millisOrNull(data['endedAt']),
    baseline: toCalibrationProfile(data['baseline']),
    // Same shape as `baseline` on purpose, so one mapper reads both.
    movingBaseline: toCalibrationProfile(data['baselineMoving']),
    movingArtefactPercent:
      typeof artefact === 'number' && Number.isFinite(artefact) ? artefact : null,
    summary: toSessionSummary(data['summary']),
    device: toDevice(data['device'])
  }
}

/**
 * One reading. `reliable` is read, never recalculated — the phone decides it, so the console
 * cannot drift away from the recording's own account of itself.
 */
export function toBiometricSample(value: unknown): BiometricSample | null {
  const data = record(value)
  if (data === null) return null
  return {
    timestampMs: num(data['t']),
    hr: num(data['hr']),
    rmssd: num(data['rmssd']),
    pnn50: num(data['pnn50']),
    sdnn: num(data['sdnn']),
    meanRr: num(data['meanRr']),
    anxietyIndex: num(data['anxietyIndex']),
    alertLevel: oneOf<AlertLevel>(ALERT_LEVELS, data['alertLevel'], 'NONE'),
    signalQuality: num(data['quality']),
    beatCount: num(data['beats']),
    isReliable: bool(data['reliable']),
    // Defaults to fully trusted, so sessions recorded before motion capture existed read as
    // measured rather than as permanently uncertain.
    confidence: num(data['confidence'], 1),
    motionLevel: motionOrNull(data['motion'])
  }
}

/**
 * Absent, or the negative sentinel the live channel uses, both mean "no motion data".
 *
 * The Realtime Database overwrites the sample node wholesale and cannot express an absent key
 * inside it, so the publisher writes -1 there. Firestore stores the field only when it exists.
 * Both have to arrive here as null, because a watch without an accelerometer must never be
 * mistaken for a perfectly still wrist.
 */
function motionOrNull(value: unknown): number | null {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) return null
  return value
}

export function toSampleChunk(snapshot: DocumentSnapshot): SampleChunk {
  const data = snapshot.data() ?? {}
  const samples = Array.isArray(data['samples'])
    ? data['samples']
        .map(toBiometricSample)
        .filter((s): s is BiometricSample => s !== null)
    : []

  return {
    id: snapshot.id,
    fromMs: num(data['fromMs']),
    toMs: num(data['toMs']),
    samples
  }
}

export function toAlert(value: unknown): Alert | null {
  const data = record(value)
  if (data === null) return null

  const actions = Array.isArray(data['suggestedActions'])
    ? data['suggestedActions']
        .map((a) => oneOf<TherapistAction>(THERAPIST_ACTIONS, a, 'PAUSE_SESSION'))
    : []

  return {
    timestampMs: num(data['t']),
    metric: oneOf<AlertMetric>(ALERT_METRICS, data['metric'], 'RMSSD'),
    value: num(data['value']),
    baseline: num(data['baseline']),
    threshold: num(data['threshold']),
    level: oneOf<AlertLevel>(ALERT_LEVELS, data['level'], 'NONE'),
    suggestedActions: actions,
    // Absent means a recording from before alerts could be held, all of which were measured.
    held: bool(data['held'])
  }
}

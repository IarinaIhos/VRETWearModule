import {
  ALERT_LEVELS,
  ALERT_METRICS,
  THERAPIST_ACTIONS,
  type Alert,
  type AlertLevel,
  type AlertMetric,
  type BiometricSample,
  type TherapistAction,
  type Waveform
} from '@domain/biometrics'
import { EMPTY_LIVE_SNAPSHOT, type LiveSnapshot } from '@domain/live'
import { SESSION_STATUSES, type SessionStatus } from '@domain/session'
import { VR_APP_STATES, type VrAppState, type VrLiveState } from '@domain/vr'

/**
 * Translation for the Realtime Database's live shapes.
 *
 * Kept apart from the Firestore mappers because the two stores genuinely differ: RTDB has no
 * Timestamp type, publishes the session phase under different names, and abbreviates the alert
 * because it is rewritten every second. Merging the two mappers would mean one file quietly
 * handling two vocabularies.
 */

type Raw = Record<string, unknown>

function asRecord(value: unknown): Raw | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as Raw)
    : null
}

function num(value: unknown, fallback = 0): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback
}

function bool(value: unknown, fallback = false): boolean {
  return typeof value === 'boolean' ? value : fallback
}

function oneOf<T extends string>(allowed: readonly T[], value: unknown, fallback: T): T {
  return typeof value === 'string' && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : fallback
}

/**
 * The phone publishes the phase machine's own names lowercased, and two of them have no
 * counterpart in the stored record: IDLE is a phone state before a session is under way, and
 * ERROR is recorded as `aborted`. Reconciling them here keeps one vocabulary above this layer.
 */
function toStatus(value: unknown): SessionStatus | null {
  if (typeof value !== 'string') return null
  if (value === 'idle') return 'created'
  if (value === 'error') return 'aborted'
  return oneOf<SessionStatus>(SESSION_STATUSES, value, 'created')
}

function toSample(value: unknown): BiometricSample | null {
  const data = asRecord(value)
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
    // Absent means a phone build predating motion capture, which was fully trusted by
    // definition — not a reading to be doubted.
    confidence: num(data['confidence'], 1),
    // The publisher writes -1 for "no accelerometer": the live node is overwritten wholesale,
    // so an absent key cannot be expressed inside it.
    motionLevel: liveMotionOrNull(data['motion'])
  }
}

function liveMotionOrNull(value: unknown): number | null {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) return null
  return value
}

function toWaveform(value: unknown): Waveform | null {
  const data = asRecord(value)
  if (data === null) return null

  const green = Array.isArray(data['green'])
    ? data['green'].filter((v): v is number => typeof v === 'number')
    : []
  if (green.length === 0) return null

  return { timestampMs: num(data['t']), samplingHz: num(data['hz'], 25), green }
}

/**
 * The live alert is a cue, not a record. It omits `threshold` — which the durable copy in
 * Firestore carries — because the therapist reading a banner mid-session needs the value and
 * the baseline, not the arithmetic behind the trigger.
 */
function toLiveAlert(value: unknown): Alert | null {
  const data = asRecord(value)
  if (data === null) return null

  const actions = Array.isArray(data['actions'])
    ? data['actions'].map((a) =>
        oneOf<TherapistAction>(THERAPIST_ACTIONS, a, 'PAUSE_SESSION')
      )
    : []

  return {
    // Absent means a phone build from before alerts could be held, all of which were measured.
    held: bool(data['held']),
    timestampMs: num(data['t']),
    metric: oneOf<AlertMetric>(ALERT_METRICS, data['metric'], 'RMSSD'),
    value: num(data['value']),
    baseline: num(data['baseline']),
    threshold: 0,
    level: oneOf<AlertLevel>(ALERT_LEVELS, data['level'], 'NONE'),
    suggestedActions: actions
  }
}

/** Unity's self-report under `live/{sessionId}/vr`. Absent until a headset attaches. */
function toVrState(value: unknown): VrLiveState | null {
  const data = asRecord(value)
  if (data === null) return null

  return {
    appState: oneOf<VrAppState>(VR_APP_STATES, data['appState'], 'idle'),
    currentFloor: num(data['currentFloor']),
    inElevator: bool(data['inElevator']),
    lastSeenAtMs: num(data['lastSeenAt']),
    // -1 is Unity's own vocabulary for "this device does not report battery".
    batteryPercent: num(data['batteryPercent'], -1),
    // Absent on builds predating video, where nothing was streaming by definition.
    videoStreaming: bool(data['videoStreaming']),
    // Temporary sender-side stats line for the Quest no-RTP investigation; dev diag only.
    videoDebug: typeof data['videoDebug'] === 'string' ? data['videoDebug'] : null
  }
}

export function toLiveSnapshot(value: unknown): LiveSnapshot {
  const data = asRecord(value)
  // The node is removed when a session stops, so absence is a normal state, not a failure.
  if (data === null) return EMPTY_LIVE_SNAPSHOT

  return {
    status: toStatus(data['status']),
    watchState: typeof data['watchState'] === 'string' ? data['watchState'] : null,
    sample: toSample(data['sample']),
    waveform: toWaveform(data['waveform']),
    lastAlert: toLiveAlert(data['lastAlert']),
    sensorError: typeof data['sensorError'] === 'string' ? data['sensorError'] : null,
    calibrationSecondsRemaining:
      typeof data['calibrationSecondsRemaining'] === 'number'
        ? data['calibrationSecondsRemaining']
        : null,
    updatedAtMs: typeof data['updatedAt'] === 'number' ? data['updatedAt'] : null,
    vr: toVrState(data['vr'])
  }
}

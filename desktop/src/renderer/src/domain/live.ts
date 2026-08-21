import type { Alert, BiometricSample, Waveform } from './biometrics'
import type { SessionStatus } from './session'
import type { VrLiveState } from './vr'

/**
 * The current state of a running session, as carried on the live channel.
 *
 * Every field here is **overwritten** rather than appended. If the waveform accumulated, a
 * therapist opening the console fifteen minutes into a session would download every sample
 * recorded so far before seeing anything; because these are fixed-size, bandwidth is constant
 * regardless of session length and a late arrival syncs instantly.
 *
 * The consequence to design around: this has no history. A console that joins mid-session sees
 * the present immediately and an empty graph. History is a separate concern, served from the
 * durable record.
 */
export interface LiveSnapshot {
  readonly status: SessionStatus | null
  readonly watchState: string | null
  readonly sample: BiometricSample | null
  readonly waveform: Waveform | null
  readonly lastAlert: Alert | null
  readonly sensorError: string | null
  /**
   * Seconds left in a resting capture, or null outside one.
   *
   * Published because a therapist who never touches the phone otherwise cannot distinguish a
   * capture in progress from one that has silently wedged.
   */
  readonly calibrationSecondsRemaining: number | null
  readonly updatedAtMs: number | null
  /**
   * The headset's self-report, published by Unity under the same node as everything else.
   *
   * Riding on this snapshot rather than its own subscription because the phone writes the
   * live node with `updateChildren`, never a whole-node set — so the `vr` child survives the
   * 1 Hz biometric traffic, and one listener guarantees the vitals and the scene a view
   * renders together were published together. Null until a headset attaches.
   */
  readonly vr: VrLiveState | null
}

export const EMPTY_LIVE_SNAPSHOT: LiveSnapshot = {
  status: null,
  watchState: null,
  sample: null,
  waveform: null,
  lastAlert: null,
  sensorError: null,
  calibrationSecondsRemaining: null,
  updatedAtMs: null,
  vr: null
}

/**
 * Live metrics accumulated by the console for charting.
 *
 * Because the channel is overwritten, the only way to plot a trend live is to keep the ticks as
 * they arrive. Bounded so a long session cannot grow without limit.
 */
export const LIVE_TREND_CAPACITY = 1_800

export function appendToTrend(
  trend: readonly BiometricSample[],
  sample: BiometricSample
): readonly BiometricSample[] {
  const last = trend[trend.length - 1]
  // The channel republishes on every field change, not only on a new reading.
  if (last !== undefined && last.timestampMs === sample.timestampMs) return trend

  const next = [...trend, sample]
  return next.length > LIVE_TREND_CAPACITY ? next.slice(next.length - LIVE_TREND_CAPACITY) : next
}

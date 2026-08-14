import type { AlertMetric, BiometricSample, CalibrationProfile } from './biometrics'

/**
 * A reading measured against the baseline it is judged by.
 *
 * "98 bpm" means nothing on its own; "98 bpm, 38% above this patient's resting rate" is the
 * clinical fact. Resting values differ enormously between people — a trained athlete may sit
 * near 80 ms RMSSD and a sedentary patient near 25 — so an absolute number cannot be read
 * without the baseline beside it.
 */
export interface Deviation {
  readonly percent: number
  /** Whether the movement is away from resting in the direction that indicates stress. */
  readonly concerning: boolean
  readonly meaningful: boolean
}

/**
 * HRV measures fall under stress while heart rate rises, so "worse" is a different sign per
 * metric. This is the same rule the alert evaluator uses on the phone.
 */
const HIGHER_IS_WORSE: Readonly<Record<AlertMetric, boolean>> = {
  RMSSD: false,
  PNN50: false,
  HEART_RATE: true,
  ANXIETY_INDEX: true
}

/** Below this, movement is noise rather than signal and is not worth colouring. */
const MEANINGFUL_PERCENT = 5

export function deviation(
  metric: AlertMetric,
  value: number,
  baseline: number
): Deviation | null {
  // A baseline of zero makes a proportion meaningless: every reading would read as infinite
  // change, including an unchanged one.
  if (baseline === 0 || !Number.isFinite(baseline) || !Number.isFinite(value)) return null

  const percent = ((value - baseline) / baseline) * 100
  const rising = percent > 0
  return {
    percent,
    concerning: rising === HIGHER_IS_WORSE[metric],
    meaningful: Math.abs(percent) >= MEANINGFUL_PERCENT
  }
}

/** Formats a deviation the way a clinician reads it: signed, and relative to resting. */
export function deviationLabel(d: Deviation): string {
  const sign = d.percent > 0 ? '+' : ''
  return `${sign}${d.percent.toFixed(0)}% vs baseline`
}

export function deviationClass(d: Deviation): string {
  if (!d.meaningful) return 'steady'
  return d.concerning ? 'down' : 'steady'
}

/** The live metrics worth showing against baseline, paired with their baseline field. */
export function baselineFor(
  metric: AlertMetric,
  profile: CalibrationProfile
): number {
  switch (metric) {
    case 'RMSSD':
      return profile.baselineRmssd
    case 'PNN50':
      return profile.baselinePnn50
    case 'HEART_RATE':
      return profile.baselineHr
    case 'ANXIETY_INDEX':
      // The anxiety index is already expressed as a fractional drop from baseline, so it has no
      // baseline of its own — zero is its resting value.
      return 0
  }
}

export function sampleValue(metric: AlertMetric, sample: BiometricSample): number {
  switch (metric) {
    case 'RMSSD':
      return sample.rmssd
    case 'PNN50':
      return sample.pnn50
    case 'HEART_RATE':
      return sample.hr
    case 'ANXIETY_INDEX':
      return sample.anxietyIndex
  }
}

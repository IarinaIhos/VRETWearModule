import type { PhoneCommandType } from './command'
import type { SessionStatus } from './session'

/**
 * Which session controls are legal, given the phase the session is actually in.
 *
 * Encoded here rather than in the buttons because it is a rule about the session, not about the
 * user interface. The watch enforces the same transitions; the console mirroring them means a
 * therapist is never offered an action that will be refused, which is the difference between a
 * disabled control and an unexplained failure.
 *
 * READY exists as a distinct phase because calibration and the session cannot overlap —
 * calibration holds a tracker the continuous session trackers will not run alongside.
 */
export interface ControlAvailability {
  readonly calibrate: boolean
  readonly start: boolean
  readonly pause: boolean
  readonly resume: boolean
  readonly stop: boolean
}

const NONE: ControlAvailability = {
  calibrate: false,
  start: false,
  pause: false,
  resume: false,
  stop: false
}

export function controlsFor(status: SessionStatus | null): ControlAvailability {
  switch (status) {
    // No phase published yet: the phone has bound but has not reported. Calibration is the only
    // sensible opening move.
    case null:
    case 'created':
      return { ...NONE, calibrate: true }

    // A capture is running and must not be interrupted by another command; stopping is still
    // allowed because a therapist must always be able to end things.
    case 'calibrating':
      return { ...NONE, stop: true }

    // Calibrated. Recalibration stays available - a capture taken while the patient was
    // restless is worth redoing before it becomes the baseline for everything that follows.
    case 'ready':
      return { ...NONE, calibrate: true, start: true }

    case 'active':
      return { ...NONE, pause: true, stop: true }

    case 'paused':
      return { ...NONE, resume: true, stop: true }

    /*
     * Finished, or failed. Calibration is offered and starting is not, deliberately.
     *
     * The relay's pipeline survives a stop — the phone can calibrate again immediately, and
     * `beginCalibration` guards only against a capture already running. But a baseline belongs
     * to one session: it is written to the session document when calibration completes, so a
     * session started from here on the previous recording's baseline would have no baseline of
     * its own, and every threshold in it would be measured against numbers stored elsewhere.
     *
     * Offering only calibration makes the correct path the available one.
     */
    case 'stopped':
    case 'aborted':
      return { ...NONE, calibrate: true }

    default:
      return NONE
  }
}

export const CONTROL_COMMANDS: Readonly<Record<keyof ControlAvailability, PhoneCommandType>> = {
  calibrate: 'CALIBRATE',
  start: 'START',
  pause: 'PAUSE',
  resume: 'RESUME',
  stop: 'STOP'
}

export const CONTROL_LABELS: Readonly<Record<keyof ControlAvailability, string>> = {
  calibrate: 'Start calibration',
  start: 'Start session',
  pause: 'Pause',
  resume: 'Resume',
  stop: 'Stop session'
}

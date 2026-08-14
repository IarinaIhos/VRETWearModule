import type { SessionStatus } from './session'

/**
 * Where a session has got to, and therefore what the therapist may do next.
 *
 * A session is a sequence, not a panel of buttons: explain, calibrate, review the baseline,
 * run, finish. At every point exactly one or two things make sense, and offering the rest
 * greyed out only invites a clinician to wonder what they did wrong.
 *
 * `status` alone cannot tell these apart, because a deliberately abandoned calibration and a
 * completed session both end up `stopped`. What separates them is what the session has to show
 * for itself — a baseline, and a summary.
 */
export type Stage =
  /** Nothing has happened yet. The patient needs a resting baseline before anything else. */
  | 'explain'
  /** A capture is running and must not be interrupted by anything except abandoning it. */
  | 'calibrating'
  /** A baseline exists. The session can start, or the capture can be redone. */
  | 'calibrated'
  /** The capture was stopped before it produced a baseline. Only a retry makes sense. */
  | 'calibration-abandoned'
  | 'running'
  | 'paused'
  /** Finished and recorded. Everything else lives in the report. */
  | 'finished'

export interface SessionSnapshotForStage {
  readonly status: SessionStatus | null
  readonly hasBaseline: boolean
  readonly hasSummary: boolean
}

export function stageOf(session: SessionSnapshotForStage): Stage {
  switch (session.status) {
    case 'calibrating':
      return 'calibrating'
    case 'active':
      return 'running'
    case 'paused':
      return 'paused'
    case 'ready':
      // READY is only reached by a capture that produced a usable baseline. If the document
      // somehow lacks one, treating it as calibrated would offer a Start that cannot work.
      return session.hasBaseline ? 'calibrated' : 'explain'
    case 'stopped':
      if (session.hasSummary) return 'finished'
      // A baseline but no summary: calibrated, then stopped before the session began. The
      // baseline is still good, so starting is legitimate.
      return session.hasBaseline ? 'calibrated' : 'calibration-abandoned'

    case 'aborted':
      if (session.hasSummary) return 'finished'
      /*
       * Never 'calibrated', even when a baseline is present.
       *
       * `aborted` is the phone's ERROR phase, which is what a failed capture produces — and a
       * baseline on the document at that point belongs to an *earlier*, successful attempt.
       * Reading it as "calibrated" would show a stale baseline as though it were this one's,
       * and offer a session the phone would refuse to start: its own calibration profile was
       * cleared when the failed capture began.
       */
      return 'calibration-abandoned'
    case 'created':
    case null:
    default:
      return 'explain'
  }
}

/**
 * Whether the console may navigate away.
 *
 * Once a session is under way the therapist is operating an instrument, not browsing records.
 * Wandering back to the caseload mid-exposure is never the intent, and the phone would keep
 * recording regardless — so the way out is to stop the session, deliberately.
 */
export function isLocked(stage: Stage): boolean {
  return stage === 'calibrating' || stage === 'running' || stage === 'paused'
}

/** Whether the elapsed clock should be running, and therefore shown at all. */
export function hasSessionClock(stage: Stage): boolean {
  return stage === 'running' || stage === 'paused'
}

export const STAGE_LABELS: Readonly<Record<Stage, string>> = {
  explain: 'not started',
  calibrating: 'calibrating',
  calibrated: 'ready',
  'calibration-abandoned': 'calibration stopped',
  running: 'active',
  paused: 'paused',
  finished: 'finished'
}

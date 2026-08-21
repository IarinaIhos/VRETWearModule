import { commandAvailability, type DevicePresence } from '@domain/clinic'
import {
  hasFailed,
  hasTimedOut,
  isInFlight,
  type PhoneCommand,
  type PhoneCommandType
} from '@domain/command'
import type { Stage } from '@domain/controls'

interface Props {
  readonly stage: Stage
  readonly presence: DevicePresence | null
  /** The phone's own feed — headset commands are reported in the headset panel. */
  readonly commands: readonly PhoneCommand[]
  readonly error: string | null
  readonly onSend: (type: PhoneCommandType) => void
}

/**
 * The controls for one stage of a session, and nothing else.
 *
 * Each stage offers only what makes sense there. A row of five buttons with four disabled tells
 * a therapist nothing except that the console is complicated; showing the one or two real
 * choices tells them what to do next.
 *
 * The buttons alone, so they can sit beside the stage they act on.
 *
 * Placing them in the header keeps the decision next to the state it follows from — a therapist
 * reads "calibrating", and the one thing they can do about it is right there.
 */
export function SessionActions({
  stage,
  presence,
  commands,
  onSend
}: Omit<Props, 'error'>): JSX.Element {
  const relay = commandAvailability(presence)
  const latest = commands[commands.length - 1]
  const pending = latest !== undefined && isInFlight(latest) ? latest : null
  const busy = pending !== null || !relay.allowed

  return (
    <div className="cluster">
        {stage === 'explain' && (
          <button type="button" className="btn go" disabled={busy} onClick={() => onSend('CALIBRATE')}>
            Begin calibration
          </button>
        )}

        {/* Mid-capture the only honest control is abandoning it. */}
        {stage === 'calibrating' && (
          <button type="button" className="btn stop" disabled={pending !== null} onClick={() => onSend('STOP')}>
            Stop calibration
          </button>
        )}

        {stage === 'calibrated' && (
          <>
            <button type="button" className="btn go" disabled={busy} onClick={() => onSend('START')}>
              Begin session
            </button>
            {/* Optional second phase: the patient stands or walks calmly, guided by the
                therapist, and the capture yields their activity-matched baseline. The session
                works without it — readings taken while moving are simply judged against the
                seated baseline, which reads posture as arousal. */}
            <button
              type="button"
              className="btn quiet"
              disabled={busy}
              onClick={() => onSend('CALIBRATE_MOVING')}
            >
              Movement calibration
            </button>
            <button type="button" className="btn quiet" disabled={busy} onClick={() => onSend('CALIBRATE')}>
              Restart calibration
            </button>
          </>
        )}

        {/* Abandoned before it produced a baseline, so there is nothing to start from. */}
        {stage === 'calibration-abandoned' && (
          <button type="button" className="btn go" disabled={busy} onClick={() => onSend('CALIBRATE')}>
            Restart calibration
          </button>
        )}

        {stage === 'running' && (
          <>
            {/* White rather than muted: pausing is a real clinical action taken mid-exposure,
                and on the blue dashboard the muted treatment reads as unavailable. */}
            <button type="button" className="btn white" disabled={busy} onClick={() => onSend('PAUSE')}>
              Pause
            </button>
            <button type="button" className="btn stop" disabled={busy} onClick={() => onSend('STOP')}>
              Stop session
            </button>
          </>
        )}

        {stage === 'paused' && (
          <>
            <button type="button" className="btn white" disabled={busy} onClick={() => onSend('RESUME')}>
              Resume
            </button>
            <button type="button" className="btn stop" disabled={busy} onClick={() => onSend('STOP')}>
              Stop session
            </button>
          </>
        )}
    </div>
  )
}

/**
 * What became of the last command, and whether the relay can carry the next one.
 *
 * Separate from the buttons because it belongs in the body of the screen rather than the
 * header — it is something to read, not something to press.
 */
export function SessionFeedback({
  presence,
  commands,
  error
}: Omit<Props, 'stage' | 'onSend'>): JSX.Element | null {
  const relay = commandAvailability(presence)
  const latest = commands[commands.length - 1]
  const pending = latest !== undefined && isInFlight(latest) ? latest : null
  const failed = latest !== undefined && hasFailed(latest) ? latest : null
  const unanswered = pending !== null && hasTimedOut(pending, Date.now())

  const nothingToSay =
    relay.reason === null && error === null && pending === null && failed === null
  if (nothingToSay) return null

  return (
    <div className="stack" style={{ gap: 10 }}>
      {relay.reason !== null && (
        <div className={relay.allowed ? 'banner warn' : 'banner crit'}>
          <div>
            <strong>{relay.reason}</strong>
            {relay.allowed
              ? 'If the phone is running, this usually clears within half a minute.'
              : 'Controls stay unavailable until the relay can carry a command.'}
          </div>
        </div>
      )}

      {error !== null && (
        <div className="banner crit">
          <div>
            <strong>{error}</strong>
          </div>
        </div>
      )}

      {pending !== null && !unanswered && (
        <p className="tiny muted">Sent {pending.type.toLowerCase()} — waiting for the phone…</p>
      )}

      {unanswered && (
        <div className="banner crit">
          <div>
            {/* The distinction §8.3 exists for: not "it failed" but "nobody answered". */}
            <strong>The phone has not responded.</strong>
            The command was written but never claimed. The phone may be offline or unable to
            reach the watch.
          </div>
        </div>
      )}

      {failed !== null && (
        <div className="banner crit">
          <div>
            <strong>{failed.type.toLowerCase()} failed</strong>
            {failed.error ?? 'No reason given.'}
          </div>
        </div>
      )}
    </div>
  )
}

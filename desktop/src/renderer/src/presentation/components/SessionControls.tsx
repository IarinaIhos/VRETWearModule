import { commandAvailability, type DevicePresence } from '@domain/clinic'
import { hasTimedOut, isInFlight, type Command } from '@domain/command'
import {
  CONTROL_COMMANDS,
  CONTROL_LABELS,
  controlsFor,
  type ControlAvailability
} from '@domain/controls'
import type { SessionStatus } from '@domain/session'

interface Props {
  readonly status: SessionStatus | null
  readonly presence: DevicePresence | null
  readonly commands: readonly Command[]
  readonly error: string | null
  readonly onSend: (control: keyof ControlAvailability) => void
}

/**
 * Every clinical action, on the desktop.
 *
 * The phone is a relay that nobody touches, so this is the only surface a therapist uses during
 * a session. Two things gate each button: whether the transition is legal for the current phase,
 * and whether the relay can actually carry it out. A control that is offered and then silently
 * does nothing is worse than one that is visibly unavailable with a reason.
 */
export function SessionControls({
  status,
  presence,
  commands,
  error,
  onSend
}: Props): JSX.Element {
  const available = controlsFor(status)
  const relay = commandAvailability(presence)

  const latest = commands[commands.length - 1]
  const pending = latest !== undefined && isInFlight(latest) ? latest : null
  const failed = latest !== undefined && latest.status === 'failed' ? latest : null
  const unanswered = pending !== null && hasTimedOut(pending, Date.now())

  return (
    <div className="controls">
      <div className="control-row">
        {(Object.keys(CONTROL_COMMANDS) as (keyof ControlAvailability)[]).map((control) => (
          <button
            key={control}
            type="button"
            className={control === 'stop' ? 'danger' : undefined}
            disabled={!available[control] || !relay.allowed || pending !== null}
            onClick={() => onSend(control)}
          >
            {CONTROL_LABELS[control]}
          </button>
        ))}
      </div>

      {!relay.allowed && relay.reason !== null && (
        <p className="banner banner-danger">
          {relay.reason} Session controls are unavailable until this is resolved.
        </p>
      )}

      {error !== null && <p className="error">{error}</p>}

      {pending !== null && !unanswered && (
        <p className="muted small">
          {pending.type} sent, waiting for the phone to acknowledge…
        </p>
      )}

      {unanswered && (
        <p className="banner banner-danger">
          {/* The distinction §8.3 exists for: not "it failed" but "nobody answered". */}
          The phone has not responded to {pending?.type}. It may be offline or unable to reach
          the watch — the command was written but never claimed.
        </p>
      )}

      {failed !== null && (
        <p className="banner banner-danger">
          {failed.type} failed: {failed.error ?? 'no reason given'}
        </p>
      )}
    </div>
  )
}

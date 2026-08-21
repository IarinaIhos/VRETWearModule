import { useEffect, useState } from 'react'

import { hasFailed, hasTimedOut, isInFlight } from '@domain/command'
import { clampFloor, VR_MAX_FLOOR, type VrCommand } from '@domain/vr'

import { useAuthStore } from '../state/authStore'
import { useLiveStore } from '../state/liveStore'
import { useVrStore } from '../state/vrStore'

/**
 * The headset panel: link it, drive it, and read it back.
 *
 * Everything rendered here comes from what the headset publishes on `live/{sessionId}/vr` —
 * never from what was last pressed. A button press is one push to the command node; the panel
 * then watches the headset's own report change. Optimistic state is deliberately absent: it
 * would survive a disconnect and show a scene that stopped playing minutes ago.
 */
export function VrControls({ sessionId }: { readonly sessionId: string }): JSX.Element {
  const therapist = useAuthStore((state) => state.therapist)

  const vr = useLiveStore((state) => state.snapshot.vr)
  const vrCommands = useLiveStore((state) => state.vrCommands)
  const vrCommandError = useLiveStore((state) => state.vrCommandError)
  const sendVrCommand = useLiveStore((state) => state.sendVr)

  const deviceId = useVrStore((state) => state.deviceId)
  const presence = useVrStore((state) => state.presence)
  const connected = useVrStore((state) => state.connected)
  const linkedSessionId = useVrStore((state) => state.linkedSessionId)
  const linking = useVrStore((state) => state.linking)
  const linkError = useVrStore((state) => state.linkError)
  const setDeviceId = useVrStore((state) => state.setDeviceId)
  const link = useVrStore((state) => state.link)
  const watch = useVrStore((state) => state.watch)
  const stopWatching = useVrStore((state) => state.stopWatching)

  const [editing, setEditing] = useState(deviceId === '')
  const [draft, setDraft] = useState(deviceId)

  useEffect(() => {
    watch()
    return stopWatching
  }, [watch, stopWatching])

  const latest: VrCommand | undefined = vrCommands[vrCommands.length - 1]
  const pending = latest !== undefined && isInFlight(latest) ? latest : null
  const unanswered = pending !== null && hasTimedOut(pending, Date.now())
  const skipped = latest !== undefined && latest.status === 'skipped_stale' ? latest : null
  const failed = latest !== undefined && hasFailed(latest) ? latest : null

  const linked = linkedSessionId === sessionId
  // The headset publishes its report, or it publishes nothing — a report also arrives from a
  // session linked before this console joined, so `vr` counts as attached even if `link` was
  // pressed elsewhere.
  const attached = vr !== null
  const offline = presence !== null && !presence.online

  /*
   * Disabled while the database is unreachable, per Unity's staleness rule: a press queued
   * offline lands with an `issuedAt` over a minute old and is refused as `skipped_stale`.
   * A disabled button is honest; a queued one is a command that already failed.
   */
  const busy = pending !== null || !connected || therapist === null

  const sendVr = (type: 'START' | 'STOP' | 'PAUSE' | 'RESUME'): void => {
    if (therapist !== null) void sendVrCommand({ type }, therapist.id)
  }
  // Absolute floors, computed from the headset's own report and clamped before sending —
  // Unity has no notion of a relative move.
  const teleport = (floor: number): void => {
    if (therapist !== null)
      void sendVrCommand({ type: 'TELEPORT', floor: clampFloor(floor) }, therapist.id)
  }

  if (editing) {
    return (
      <>
        <h3>VR headset</h3>
        <p className="tiny muted">
          The device id is shown on the headset&rsquo;s overlay while it idles.
        </p>
        <div className="cluster" style={{ marginTop: 8 }}>
          <input
            value={draft}
            placeholder="Device id"
            onChange={(event) => setDraft(event.target.value)}
            style={{ flex: 1, minWidth: 0 }}
          />
          <button
            type="button"
            className="btn sm"
            disabled={draft.trim() === ''}
            onClick={() => {
              setDeviceId(draft)
              setEditing(false)
            }}
          >
            Save
          </button>
        </div>
      </>
    )
  }

  return (
    <>
      <div className="card-head" style={{ marginBottom: 6 }}>
        <h3 style={{ margin: 0 }}>VR headset</h3>
        <span
          className={presence === null ? 'pill' : presence.online ? 'pill ok' : 'pill crit'}
          title={deviceId}
        >
          {presence === null ? 'unknown' : presence.online ? 'online' : 'offline'}
        </span>
      </div>

      {!connected && (
        <p className="tiny muted">
          <strong>No database connection.</strong> VR controls are disabled — a command sent now
          would arrive stale and be refused.
        </p>
      )}

      {!linked && !attached && (
        <div className="stack" style={{ gap: 8 }}>
          {offline && (
            <p className="tiny muted">The headset has not reported in. Check it is on and idle.</p>
          )}
          <div className="cluster">
            <button
              type="button"
              className="btn go sm"
              disabled={linking || !connected || therapist === null}
              onClick={() => therapist && void link(sessionId, therapist.id)}
            >
              {linking ? 'Linking…' : 'Link headset'}
            </button>
            <button
              type="button"
              className="btn quiet sm"
              onClick={() => {
                setDraft(deviceId)
                setEditing(true)
              }}
            >
              Change device
            </button>
          </div>
        </div>
      )}

      {linkError !== null && (
        <p className="tiny" style={{ color: 'var(--red, #D93B30)', marginTop: 6 }}>
          {linkError}
        </p>
      )}

      {vrCommandError !== null && (
        <p className="tiny" style={{ color: 'var(--red, #D93B30)', marginTop: 6 }}>
          {vrCommandError}
        </p>
      )}

      {(linked || attached) && !attached && (
        <p className="tiny muted" style={{ marginTop: 6 }}>
          Linked. Waiting for the headset to report&hellip;
        </p>
      )}

      {attached && vr !== null && (
        <div className="stack" style={{ gap: 8, marginTop: 4 }}>
          <div className="cluster" style={{ gap: 6 }}>
            <span className={vr.appState === 'running' ? 'pill ok' : 'pill'}>{vr.appState}</span>
            {vr.batteryPercent >= 0 && (
              <span className={vr.batteryPercent <= 15 ? 'pill warn' : 'pill'}>
                {vr.batteryPercent}%
              </span>
            )}
          </div>

          <div className="cluster">
            {vr.appState === 'idle' && (
              <button type="button" className="btn go sm" disabled={busy} onClick={() => sendVr('START')}>
                Start scene
              </button>
            )}
            {vr.appState === 'running' && (
              <button type="button" className="btn white sm" disabled={busy} onClick={() => sendVr('PAUSE')}>
                Pause
              </button>
            )}
            {vr.appState === 'paused' && (
              <button type="button" className="btn white sm" disabled={busy} onClick={() => sendVr('RESUME')}>
                Resume
              </button>
            )}
            {vr.appState !== 'idle' && (
              <button type="button" className="btn stop sm" disabled={busy} onClick={() => sendVr('STOP')}>
                Stop
              </button>
            )}
          </div>

          <div className="intensity-ctrl">
            {/* Floor moves are offered only mid-exposure: Unity would execute a TELEPORT while
                paused, but the therapist should not be handed the option. */}
            <button
              className="intensity-btn"
              disabled={busy || vr.appState !== 'running' || vr.currentFloor <= 0}
              onClick={() => teleport(vr.currentFloor - 1)}
            >
              -
            </button>
            <span>
              Floor {vr.currentFloor}
              {vr.inElevator ? ' · in elevator' : ''}
            </span>
            <button
              className="intensity-btn"
              disabled={busy || vr.appState !== 'running' || vr.currentFloor >= VR_MAX_FLOOR}
              onClick={() => teleport(vr.currentFloor + 1)}
            >
              +
            </button>
          </div>
        </div>
      )}

      {pending !== null && !unanswered && (
        <p className="tiny muted" style={{ marginTop: 6 }}>
          Sent {pending.type.toLowerCase()} — waiting for the headset&hellip;
        </p>
      )}

      {unanswered && (
        <p className="tiny" style={{ color: 'var(--red, #D93B30)', marginTop: 6 }}>
          <strong>The headset has not responded.</strong> The command was written but never
          claimed.
        </p>
      )}

      {/* Never retried silently: Unity refused this entry for good, and a fresh press is a
          fresh push with a fresh timestamp. The therapist decides whether to press again. */}
      {skipped !== null && (
        <p className="tiny" style={{ color: 'var(--red, #D93B30)', marginTop: 6 }}>
          <strong>{skipped.type.toLowerCase()} was not executed</strong> — it reached the headset
          too late. Press again if it is still wanted.
        </p>
      )}

      {failed !== null && (
        <p className="tiny" style={{ color: 'var(--red, #D93B30)', marginTop: 6 }}>
          <strong>{failed.type.toLowerCase()} failed.</strong> {failed.error ?? 'No reason given.'}
        </p>
      )}
    </>
  )
}

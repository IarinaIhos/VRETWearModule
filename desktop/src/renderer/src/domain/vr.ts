/**
 * What the headset reports and what may be asked of it.
 *
 * The contract is deliberately one-directional in each direction: the console's buttons are
 * events pushed to the command node, and everything the console *renders* comes from what the
 * headset publishes back on `live/{sessionId}/vr`. There is no optimistic state anywhere —
 * a "playing" flag held on this side would survive a disconnect and lie about a headset that
 * has long since stopped.
 */

import type { CommandRecord } from './command'

export const VR_APP_STATES = ['idle', 'running', 'paused'] as const
export type VrAppState = (typeof VR_APP_STATES)[number]

/** The headset's self-report, batched by Unity to at most two writes a second. */
export interface VrLiveState {
  readonly appState: VrAppState
  readonly currentFloor: number
  readonly inElevator: boolean
  readonly lastSeenAtMs: number
  /** -1 means the device does not report battery, not an empty one. */
  readonly batteryPercent: number
  /**
   * True only while Unity's video peer connection reports "connected". A claim, not proof:
   * the console's stale overlay is driven by frame arrival and never by this flag, which can
   * keep saying true over a frozen picture. Rendered as a secondary indicator only.
   */
  readonly videoStreaming: boolean
  /**
   * Sender-side WebRTC stats line Unity publishes while a peer exists (temporary Quest
   * no-RTP diagnostic): `src:` is frames captured, `enc:` frames encoded, `sent:`/`bytes:`
   * what left the device. Dev diagnostics only — null on builds without it.
   */
  readonly videoDebug: string | null
}

/**
 * The headset's presence node — same shape idea as the relay phone's, but a different device
 * type and looked up by a device id the therapist configures rather than a pointer the phone
 * writes. `online` flips false server-side via onDisconnect when the headset loses network.
 */
export interface VrPresence {
  readonly deviceId: string
  readonly online: boolean
  readonly lastSeenAtMs: number
  readonly therapistId: string
  readonly deviceType: string
}

/**
 * What Unity executes. Four of these share names with the phone's vocabulary and none of them
 * are the same commands — a VR "START" starts the scene, not the recording — which is exactly
 * why the two vocabularies are separate types on separate channels rather than one union told
 * apart by a field.
 */
export const VR_COMMANDS = ['START', 'STOP', 'PAUSE', 'RESUME', 'TELEPORT'] as const
export type VrCommandType = (typeof VR_COMMANDS)[number]

/**
 * A headset command as asked for. TELEPORT carries an absolute floor — the headset has no
 * notion of a relative move, so "+1" is computed from the floor the headset last reported and
 * clamped before it is ever sent.
 */
export type VrCommandRequest =
  | { readonly type: Exclude<VrCommandType, 'TELEPORT'> }
  | { readonly type: 'TELEPORT'; readonly floor: number }

export interface VrCommand extends CommandRecord<VrCommandType> {
  /** TELEPORT's destination; null on every other command. */
  readonly floor: number | null
}

/**
 * The tower serves floors 0–10 (10 = the helipad deck); Unity rejects anything above with a
 * command error (`SessionCommand.MaxTeleportFloor = 10`). Unity only understands absolute
 * floors — "+1" is computed here from the floor the headset last reported, never from what
 * was last pressed.
 */
export const VR_MAX_FLOOR = 10

export function clampFloor(floor: number): number {
  return Math.max(0, Math.min(VR_MAX_FLOOR, Math.round(floor)))
}

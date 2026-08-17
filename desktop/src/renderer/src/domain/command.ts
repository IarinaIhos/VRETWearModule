/**
 * Commands the desktop issues to the rest of the system.
 *
 * A command is a protocol, not a fire-and-forget write. With nobody watching the phone, the
 * therapist must be able to tell "never delivered" from "delivered but failed", so every
 * command carries explicit state and the desktop reports one that never leaves `pending` as an
 * unresponsive phone rather than letting it look like it worked.
 */

/**
 * Which component owns a command.
 *
 * The node has more than one consumer: the phone drives the watch, the VR application takes
 * intensity changes. Each acts only on commands addressed to it. Without this a consumer would
 * acknowledge work it never performed, which is worse than silence — the desktop would believe
 * it.
 */
export const COMMAND_TARGETS = ['PHONE', 'VR'] as const
export type CommandTarget = (typeof COMMAND_TARGETS)[number]

export const PHONE_COMMANDS = [
  'CALIBRATE',
  'CALIBRATE_MOVING',
  'START',
  'PAUSE',
  'RESUME',
  'STOP'
] as const
export type PhoneCommandType = (typeof PHONE_COMMANDS)[number]

export const VR_COMMANDS = ['DECREASE_INTENSITY', 'INCREASE_INTENSITY'] as const
export type VrCommandType = (typeof VR_COMMANDS)[number]

export type CommandType = PhoneCommandType | VrCommandType

export const COMMAND_STATUSES = ['pending', 'acknowledged', 'completed', 'failed'] as const
export type CommandStatus = (typeof COMMAND_STATUSES)[number]

export interface Command {
  readonly id: string
  readonly target: CommandTarget
  readonly type: CommandType
  readonly status: CommandStatus
  readonly issuedAtMs: number
  readonly issuedBy: string
  readonly acknowledgedAtMs: number | null
  readonly completedAtMs: number | null
  readonly error: string | null
}

export function targetFor(type: CommandType): CommandTarget {
  return (VR_COMMANDS as readonly string[]).includes(type) ? 'VR' : 'PHONE'
}

/**
 * A command is still in flight until the owning device answers.
 *
 * Note that `completed` means the device accepted and began the action, **not** that the action
 * finished — a calibration reports completed within milliseconds while the capture runs for
 * another half-minute. Progress belongs to the session phase on the live channel; this status
 * only ever tells you whether the device is listening and able.
 */
export function isInFlight(command: Command): boolean {
  return command.status === 'pending' || command.status === 'acknowledged'
}

/** How long to wait before calling a command undelivered. */
export const COMMAND_TIMEOUT_MS = 10_000

export function hasTimedOut(command: Command, nowMs: number): boolean {
  return command.status === 'pending' && nowMs - command.issuedAtMs > COMMAND_TIMEOUT_MS
}

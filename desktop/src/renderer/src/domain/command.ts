/**
 * The command protocol, and the phone's vocabulary of it.
 *
 * A command is a protocol, not a fire-and-forget write. With nobody watching the phone, the
 * therapist must be able to tell "never delivered" from "delivered but failed", so every
 * command carries explicit state and the desktop reports one that never leaves `pending` as an
 * unresponsive device rather than letting it look like it worked.
 *
 * The phone and the headset are separate consumers with separate vocabularies, and above the
 * transport they never mix: the phone's commands live here, the headset's in `vr.ts`, and each
 * flows through its own channel. That the two happen to share a database node is the
 * transport's business — expressed there by a `target` field the adapters stamp and filter on,
 * and nowhere else. What the vocabularies share is only the protocol below: what a status
 * means, what counts as in flight, and when silence becomes a verdict.
 */

export const PHONE_COMMANDS = [
  'CALIBRATE',
  'CALIBRATE_MOVING',
  'START',
  'PAUSE',
  'RESUME',
  'STOP'
] as const
export type PhoneCommandType = (typeof PHONE_COMMANDS)[number]

/**
 * `failed` and `error` are the same verdict from different devices — the phone writes the
 * former, Unity the latter. `skipped_stale` is Unity refusing a command whose `issuedAt` was
 * more than a minute old at receipt: a patient-safety rule (a delayed "teleport to floor 12"
 * executing after a reconnect is exactly what must never happen), so a skipped command is
 * surfaced to the therapist and never silently retried.
 */
export const COMMAND_STATUSES = [
  'pending',
  'acknowledged',
  'completed',
  'failed',
  'skipped_stale',
  'error'
] as const
export type CommandStatus = (typeof COMMAND_STATUSES)[number]

/**
 * What every command looks like once written, whichever device it addresses. The type
 * parameter is the vocabulary, so a phone command and a headset command are different types to
 * the compiler even though the protocol around them is identical.
 */
export interface CommandRecord<T extends string> {
  readonly id: string
  readonly type: T
  readonly status: CommandStatus
  readonly issuedAtMs: number
  readonly issuedBy: string
  readonly acknowledgedAtMs: number | null
  readonly completedAtMs: number | null
  readonly error: string | null
}

export type PhoneCommand = CommandRecord<PhoneCommandType>

/**
 * A command is still in flight until the owning device answers.
 *
 * Note that `completed` means the device accepted and began the action, **not** that the action
 * finished — a calibration reports completed within milliseconds while the capture runs for
 * another half-minute. Progress belongs to the session phase on the live channel; this status
 * only ever tells you whether the device is listening and able.
 */
export function isInFlight(command: CommandRecord<string>): boolean {
  return command.status === 'pending' || command.status === 'acknowledged'
}

/** The device said no — as opposed to never answering, which `hasTimedOut` detects. */
export function hasFailed(command: CommandRecord<string>): boolean {
  return command.status === 'failed' || command.status === 'error'
}

/** How long to wait before calling a command undelivered. */
export const COMMAND_TIMEOUT_MS = 10_000

export function hasTimedOut(command: CommandRecord<string>, nowMs: number): boolean {
  return command.status === 'pending' && nowMs - command.issuedAtMs > COMMAND_TIMEOUT_MS
}

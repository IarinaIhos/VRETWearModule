import { onValue, push, ref, serverTimestamp, set, update } from 'firebase/database'

import type {
  PhoneCommandChannel,
  SessionIndexWriter,
  Unsubscribe,
  VrCommandChannel
} from '@application/ports'
import {
  COMMAND_STATUSES,
  PHONE_COMMANDS,
  type CommandRecord,
  type CommandStatus,
  type PhoneCommand,
  type PhoneCommandType
} from '@domain/command'
import {
  VR_COMMANDS,
  type VrCommand,
  type VrCommandRequest,
  type VrCommandType
} from '@domain/vr'

import { realtimeDatabase } from './firebase'

const COMMANDS = 'commands'
const SESSION_INDEX = 'sessionIndex'

/**
 * The wire-level addressing. Unity's contract fixes the schema: one `commands/{sessionId}`
 * node for every consumer, told apart by this field. That fact stops here — above this file
 * the phone's channel and the headset's channel are separate ports with separate vocabularies,
 * and neither ever sees the other's traffic.
 */
const TARGET_PHONE = 'PHONE'
const TARGET_VR = 'VR'

/**
 * Writes the ownership mirror so commands and live traffic for a session are authorised.
 *
 * Deliberately does not set `active`: whether a session is running is the phone's business —
 * it is the only component that knows — and claiming otherwise from here would make the flag
 * lie the moment a therapist created a session and walked away.
 */
export class RtdbSessionIndexWriter implements SessionIndexWriter {
  async register(sessionId: string, therapistId: string, patientId: string): Promise<void> {
    await update(ref(realtimeDatabase(), `${SESSION_INDEX}/${sessionId}`), {
      therapistId,
      patientId
    })
  }
}

/** Commands the relay phone consumes: calibration and the session lifecycle. */
export class RtdbPhoneCommandChannel implements PhoneCommandChannel {
  async issue(sessionId: string, type: PhoneCommandType, issuedBy: string): Promise<string> {
    return issueCommand(sessionId, { target: TARGET_PHONE, type }, issuedBy)
  }

  observe(
    sessionId: string,
    listener: (commands: readonly PhoneCommand[]) => void
  ): Unsubscribe {
    // An entry with no target at all is the phone's: it predates the headset, from builds
    // where the phone was the node's only consumer — the phone itself tolerates it the same way.
    return observeCommands(sessionId, listener, (target, id, data) =>
      target !== TARGET_VR ? toPhoneCommand(id, data) : null
    )
  }
}

/** Commands the headset consumes: the scene lifecycle and absolute-floor teleports. */
export class RtdbVrCommandChannel implements VrCommandChannel {
  async issue(sessionId: string, request: VrCommandRequest, issuedBy: string): Promise<string> {
    return issueCommand(
      sessionId,
      {
        target: TARGET_VR,
        type: request.type,
        ...(request.type === 'TELEPORT' ? { floor: request.floor } : {})
      },
      issuedBy
    )
  }

  observe(sessionId: string, listener: (commands: readonly VrCommand[]) => void): Unsubscribe {
    return observeCommands(sessionId, listener, (target, id, data) =>
      target === TARGET_VR ? toVrCommand(id, data) : null
    )
  }
}

async function issueCommand(
  sessionId: string,
  payload: Record<string, unknown>,
  issuedBy: string
): Promise<string> {
  // One press, one push, one new key — never a rewrite of an existing entry. Unity persists
  // the keys of completed and skipped commands on-device, so a reused key would be ignored.
  const node = push(ref(realtimeDatabase(), `${COMMANDS}/${sessionId}`))

  try {
    await set(node, {
      ...payload,
      status: 'pending' satisfies CommandStatus,
      // The server's clock, never the laptop's: Unity judges staleness against `issuedAt`,
      // and a skewed local clock would have every command refused as too old.
      issuedAt: serverTimestamp(),
      issuedBy
    })
  } catch (error) {
    throw new Error(friendlyMessage(error))
  }

  if (node.key === null) throw new Error('Realtime Database returned no key for the command')
  return node.key
}

/**
 * One subscription shape for both channels: the node is shared, so each listener reads all of
 * it and keeps only the entries its converter claims. Two live listeners on the same node cost
 * one wire subscription — the SDK fans out locally.
 */
function observeCommands<T extends { readonly issuedAtMs: number }>(
  sessionId: string,
  listener: (commands: readonly T[]) => void,
  convert: (target: unknown, id: string, data: Record<string, unknown>) => T | null
): Unsubscribe {
  return onValue(
    ref(realtimeDatabase(), `${COMMANDS}/${sessionId}`),
    (snapshot) => {
      const value: unknown = snapshot.val()
      if (typeof value !== 'object' || value === null) {
        listener([])
        return
      }

      const commands = Object.entries(value as Record<string, unknown>)
        .map(([id, raw]) => {
          const data = asRecord(raw)
          return data === null ? null : convert(data['target'], id, data)
        })
        .filter((command): command is T => command !== null)
        .sort((a, b) => a.issuedAtMs - b.issuedAtMs)

      listener(commands)
    },
    (error) => {
      // An empty list reads as "no commands issued", which is what a healthy new session looks
      // like. A refused read looks identical from the outside, so it has to say so here.
      console.error(`Command subscription failed for session ${sessionId}`, error)
      listener([])
    }
  )
}

/**
 * Names the one cause a therapist can do something about.
 *
 * The rule on `commands/{sessionId}` authorises against `sessionIndex/{sessionId}/therapistId`,
 * so a command is refused when that mirror is missing — which happens when neither the console
 * nor the phone managed to write it. Reported as `PERMISSION_DENIED`, it reads as an account
 * problem and sends the therapist to check their credentials, which are fine. Saying which
 * record is missing points at the phone, where the answer actually is.
 */
function friendlyMessage(error: unknown): string {
  const text = error instanceof Error ? error.message : String(error)
  if (/permission[_ ]denied/i.test(text)) {
    return (
      'The Realtime Database refused the command. This session has no ownership record in ' +
      '`sessionIndex`, which is written by whichever of the console or the phone reaches the ' +
      'database first. Check the phone is running and signed in as you, then try again.'
    )
  }
  return text === '' ? 'Could not send the command.' : text
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : null
}

function toPhoneCommand(id: string, data: Record<string, unknown>): PhoneCommand | null {
  const type = data['type']
  if (
    typeof type !== 'string' ||
    !(PHONE_COMMANDS as readonly string[]).includes(type)
  ) {
    return null
  }
  return { ...toRecordFields(id, data), type: type as PhoneCommandType }
}

function toVrCommand(id: string, data: Record<string, unknown>): VrCommand | null {
  const type = data['type']
  if (typeof type !== 'string' || !(VR_COMMANDS as readonly string[]).includes(type)) {
    return null
  }
  return {
    ...toRecordFields(id, data),
    type: type as VrCommandType,
    floor: typeof data['floor'] === 'number' ? data['floor'] : null
  }
}

function toRecordFields(
  id: string,
  data: Record<string, unknown>
): Omit<CommandRecord<string>, 'type'> {
  const status = data['status']
  return {
    id,
    status:
      typeof status === 'string' && (COMMAND_STATUSES as readonly string[]).includes(status)
        ? (status as CommandStatus)
        : 'pending',
    issuedAtMs: typeof data['issuedAt'] === 'number' ? data['issuedAt'] : 0,
    issuedBy: typeof data['issuedBy'] === 'string' ? data['issuedBy'] : '',
    acknowledgedAtMs:
      typeof data['acknowledgedAt'] === 'number' ? data['acknowledgedAt'] : null,
    completedAtMs: typeof data['completedAt'] === 'number' ? data['completedAt'] : null,
    error: typeof data['error'] === 'string' ? data['error'] : null
  }
}

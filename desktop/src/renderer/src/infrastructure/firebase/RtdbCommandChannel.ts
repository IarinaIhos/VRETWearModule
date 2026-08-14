import { onValue, push, ref, serverTimestamp, set, update } from 'firebase/database'

import type { CommandChannel, SessionIndexWriter, Unsubscribe } from '@application/ports'
import {
  COMMAND_STATUSES,
  targetFor,
  type Command,
  type CommandStatus,
  type CommandType
} from '@domain/command'

import { realtimeDatabase } from './firebase'

const COMMANDS = 'commands'
const SESSION_INDEX = 'sessionIndex'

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

/**
 * Issues commands and watches what became of them.
 *
 * The desktop writes; the phone and, later, the VR application read. Every command is addressed
 * with a `target` so each consumer acts only on its own — without it a consumer would
 * acknowledge work it never performed, and the console would have no way to know it was being
 * told something untrue.
 */
export class RtdbCommandChannel implements CommandChannel {
  async issue(sessionId: string, type: CommandType, issuedBy: string): Promise<string> {
    const node = push(ref(realtimeDatabase(), `${COMMANDS}/${sessionId}`))

    try {
      await set(node, {
        target: targetFor(type),
        type,
        status: 'pending' satisfies CommandStatus,
        issuedAt: serverTimestamp(),
        issuedBy
      })
    } catch (error) {
      throw new Error(friendlyMessage(error))
    }

    if (node.key === null) throw new Error('Realtime Database returned no key for the command')
    return node.key
  }

  observe(sessionId: string, listener: (commands: readonly Command[]) => void): Unsubscribe {
    return onValue(
      ref(realtimeDatabase(), `${COMMANDS}/${sessionId}`),
      (snapshot) => listener(toCommands(snapshot.val())),
      (error) => {
        // An empty list reads as "no commands issued", which is what a healthy new session looks
        // like. A refused read looks identical from the outside, so it has to say so here.
        console.error(`Command subscription failed for session ${sessionId}`, error)
        listener([])
      }
    )
  }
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

function toCommands(value: unknown): readonly Command[] {
  if (typeof value !== 'object' || value === null) return []

  return Object.entries(value as Record<string, unknown>)
    .map(([id, raw]) => toCommand(id, raw))
    .filter((command): command is Command => command !== null)
    .sort((a, b) => a.issuedAtMs - b.issuedAtMs)
}

function toCommand(id: string, value: unknown): Command | null {
  if (typeof value !== 'object' || value === null) return null
  const data = value as Record<string, unknown>

  const type = data['type']
  if (typeof type !== 'string') return null

  const status = data['status']

  return {
    id,
    target: data['target'] === 'VR' ? 'VR' : 'PHONE',
    type: type as CommandType,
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

import { onValue, push, ref, serverTimestamp, set } from 'firebase/database'

import type { CommandChannel, Unsubscribe } from '@application/ports'
import {
  COMMAND_STATUSES,
  targetFor,
  type Command,
  type CommandStatus,
  type CommandType
} from '@domain/command'

import { realtimeDatabase } from './firebase'

const COMMANDS = 'commands'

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

    await set(node, {
      target: targetFor(type),
      type,
      status: 'pending' satisfies CommandStatus,
      issuedAt: serverTimestamp(),
      issuedBy
    })

    if (node.key === null) throw new Error('Realtime Database returned no key for the command')
    return node.key
  }

  observe(sessionId: string, listener: (commands: readonly Command[]) => void): Unsubscribe {
    return onValue(
      ref(realtimeDatabase(), `${COMMANDS}/${sessionId}`),
      (snapshot) => listener(toCommands(snapshot.val())),
      () => listener([])
    )
  }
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

import { onValue, ref, serverTimestamp, update } from 'firebase/database'

import type { Unsubscribe, VrGateway } from '@application/ports'
import type { VrPresence } from '@domain/vr'

import { realtimeDatabase } from './firebase'

const VR_LINK = 'vrLink'
const SESSION_INDEX = 'sessionIndex'
const PRESENCE = 'presence'

/**
 * The headset's attachment point.
 *
 * `vrLink/{vrDeviceId}` is what tells an idle headset which session to join — it listens to its
 * own node and re-attaches within seconds of it changing. The link is written with `update`
 * rather than `set` so a concurrent writer of another field is not clobbered, and the session
 * is registered in `sessionIndex` first because the rules on `commands` and `live` authorise
 * against that entry: linked before registered, the headset would attach and then have every
 * write refused.
 */
export class RtdbVrGateway implements VrGateway {
  async attach(vrDeviceId: string, sessionId: string, therapistId: string): Promise<void> {
    try {
      // Idempotent when the console already registered the session at creation; load-bearing
      // when that write is still in flight, since the order is what the rules depend on.
      await update(ref(realtimeDatabase(), `${SESSION_INDEX}/${sessionId}`), { therapistId })
      await update(ref(realtimeDatabase(), `${VR_LINK}/${vrDeviceId}`), {
        sessionId,
        therapistId,
        updatedAt: serverTimestamp()
      })
    } catch (error) {
      throw new Error(friendlyLinkMessage(error))
    }
  }

  observePresence(
    vrDeviceId: string,
    listener: (presence: VrPresence | null) => void
  ): Unsubscribe {
    return onValue(
      ref(realtimeDatabase(), `${PRESENCE}/${vrDeviceId}`),
      (snapshot) => listener(toVrPresence(vrDeviceId, snapshot.val())),
      (error) => {
        /*
         * Logged, because null is about to claim "no headset has reported in" — and a refused
         * read means the opposite: the node exists and belongs to another therapist, which is
         * what a mistyped device id looks like from here.
         */
        console.error(`VR presence subscription failed for device ${vrDeviceId}`, error)
        listener(null)
      }
    )
  }

  observeConnected(listener: (connected: boolean) => void): Unsubscribe {
    // `.info/connected` is maintained by the SDK itself and needs no rules.
    return onValue(ref(realtimeDatabase(), '.info/connected'), (snapshot) =>
      listener(snapshot.val() === true)
    )
  }
}

/**
 * A refused link write has exactly two causes a therapist can tell apart: the device id is not
 * one the rules let them claim (someone else's headset, or a typo), or the session was never
 * registered. Saying so beats `PERMISSION_DENIED`, which reads as a sign-in problem.
 */
function friendlyLinkMessage(error: unknown): string {
  const text = error instanceof Error ? error.message : String(error)
  if (/permission[_ ]denied/i.test(text)) {
    return (
      'The database refused to link the headset. Check the device id against the one on the ' +
      "headset's overlay — a headset already linked by another therapist cannot be claimed " +
      'from here.'
    )
  }
  return text === '' ? 'Could not link the headset.' : text
}

function toVrPresence(deviceId: string, value: unknown): VrPresence | null {
  if (typeof value !== 'object' || value === null) return null
  const data = value as Record<string, unknown>

  return {
    deviceId,
    online: data['online'] === true,
    lastSeenAtMs: typeof data['lastSeenAt'] === 'number' ? data['lastSeenAt'] : 0,
    therapistId: typeof data['therapistId'] === 'string' ? data['therapistId'] : '',
    deviceType: typeof data['deviceType'] === 'string' ? data['deviceType'] : 'unknown'
  }
}

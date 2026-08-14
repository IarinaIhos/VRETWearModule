import { doc, onSnapshot } from 'firebase/firestore'
import { onValue, ref } from 'firebase/database'

import type { PresenceMonitor, Unsubscribe } from '@application/ports'
import type { DevicePresence } from '@domain/clinic'

import { firestore, realtimeDatabase } from './firebase'

const THERAPISTS = 'therapists'
const PRESENCE = 'presence'

/**
 * Watches whether the relay phone is alive.
 *
 * Two hops, and the first one is not incidental: presence is keyed by device id, and the RTDB
 * rules deliberately refuse a read of the whole `presence` branch — a therapist should not be
 * able to enumerate every device in the deployment to find their own. So the phone records its
 * device id on the therapist document, and this follows that pointer to exactly one node.
 */
export class RtdbPresenceMonitor implements PresenceMonitor {
  observeForTherapist(
    therapistId: string,
    listener: (presence: DevicePresence | null) => void
  ): Unsubscribe {
    let presenceUnsubscribe: Unsubscribe | null = null

    const therapistUnsubscribe = onSnapshot(
      doc(firestore(), THERAPISTS, therapistId),
      (snapshot) => {
        const deviceId = snapshot.data()?.['deviceId']

        presenceUnsubscribe?.()
        presenceUnsubscribe = null

        if (typeof deviceId !== 'string' || deviceId === '') {
          /*
           * No phone has ever bound to this therapist. Distinct from "the phone is offline",
           * and the console says so rather than implying a device exists that is merely quiet.
           *
           * Logged because this branch and a refused presence read produce the identical
           * "no relay" banner from opposite causes — a missing pointer means the phone never
           * recorded itself, a refused read means it did and this console cannot see it. Told
           * apart only here, they are the difference between looking at the phone and looking
           * at the rules.
           */
          console.warn(
            `No relay device recorded on therapists/${therapistId}. The phone writes this ` +
              `field when it signs in; without it the console has no presence node to watch.`
          )
          listener(null)
          return
        }

        console.info(`Watching relay presence for device ${deviceId}`)

        presenceUnsubscribe = onValue(
          ref(realtimeDatabase(), `${PRESENCE}/${deviceId}`),
          (presenceSnapshot) => listener(toPresence(deviceId, presenceSnapshot.val())),
          (error) => {
            /*
             * Logged, because null is about to claim something this does not know.
             *
             * The console renders a null presence as "no relay phone has reported in" — a
             * statement about the phone. A refused read is a statement about this console: the
             * presence rules authorise on `therapistId`, so being denied means the node belongs
             * to somebody else, which is the opposite of nobody having reported in.
             */
            console.error(`Presence subscription failed for device ${deviceId}`, error)
            listener(null)
          }
        )
      },
      (error) => {
        console.error('Could not read the therapist record to find the relay device', error)
        listener(null)
      }
    )

    return () => {
      presenceUnsubscribe?.()
      therapistUnsubscribe()
    }
  }
}

function toPresence(deviceId: string, value: unknown): DevicePresence | null {
  if (typeof value !== 'object' || value === null) return null
  const data = value as Record<string, unknown>

  return {
    deviceId,
    therapistId: typeof data['therapistId'] === 'string' ? data['therapistId'] : '',
    online: data['online'] === true,
    lastSeenAtMs: typeof data['lastSeenAt'] === 'number' ? data['lastSeenAt'] : 0,
    watchReachable: data['watchReachable'] === true,
    watchState: typeof data['watchState'] === 'string' ? data['watchState'] : 'unknown',
    sensorError: typeof data['sensorError'] === 'string' ? data['sensorError'] : null
  }
}

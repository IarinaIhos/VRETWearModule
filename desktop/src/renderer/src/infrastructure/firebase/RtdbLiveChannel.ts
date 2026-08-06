import { onValue, ref } from 'firebase/database'

import type { LiveChannel, Unsubscribe } from '@application/ports'
import { EMPTY_LIVE_SNAPSHOT, type LiveSnapshot } from '@domain/live'

import { realtimeDatabase } from './firebase'
import { toLiveSnapshot } from './liveMappers'

const LIVE = 'live'

/**
 * Subscription to the live channel.
 *
 * A single listener on `live/{sessionId}` rather than one per field: the whole node is small
 * and fixed-size by design, so fetching all of it costs less than the bookkeeping of five
 * separate subscriptions — and it guarantees the sample, waveform and phase a view renders
 * together were actually published together.
 */
export class RtdbLiveChannel implements LiveChannel {
  observe(sessionId: string, listener: (snapshot: LiveSnapshot) => void): Unsubscribe {
    const node = ref(realtimeDatabase(), `${LIVE}/${sessionId}`)

    return onValue(
      node,
      (snapshot) => listener(toLiveSnapshot(snapshot.val())),
      (error) => {
        // Almost always a rules failure, which means `sessionIndex/{sessionId}` is missing —
        // that mirror is what the live rules authorise against.
        console.error('Live channel subscription failed', error)
        listener(EMPTY_LIVE_SNAPSHOT)
      }
    )
  }
}

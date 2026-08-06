import { create } from 'zustand'

import type { BiometricSample } from '@domain/biometrics'
import type { DevicePresence } from '@domain/clinic'
import type { Command, PhoneCommandType } from '@domain/command'
import { appendToTrend, EMPTY_LIVE_SNAPSHOT, type LiveSnapshot } from '@domain/live'
import type { Unsubscribe } from '@application/ports'
import { deps } from '../../composition'

/**
 * The live session view model.
 *
 * The trend array is the console's own memory. `live/{sessionId}` is overwritten every second
 * and therefore has no past, so the only way to draw a line rather than a number is to keep the
 * ticks as they arrive. A console opened mid-session starts with an empty graph that fills
 * forward — deliberately, because the alternative is stitching a Firestore backfill onto a
 * live stream and having to defend the join.
 */
interface LiveState {
  readonly sessionId: string | null
  readonly snapshot: LiveSnapshot
  readonly trend: readonly BiometricSample[]
  readonly connectedAtMs: number | null
  readonly commands: readonly Command[]
  readonly presence: DevicePresence | null
  readonly commandError: string | null

  readonly watch: (sessionId: string, therapistId: string) => void
  readonly stopWatching: () => void
  readonly send: (type: PhoneCommandType, therapistId: string) => Promise<void>
}

let liveSubscription: Unsubscribe | null = null
let commandSubscription: Unsubscribe | null = null
let presenceSubscription: Unsubscribe | null = null

export const useLiveStore = create<LiveState>((set, get) => ({
  sessionId: null,
  snapshot: EMPTY_LIVE_SNAPSHOT,
  trend: [],
  connectedAtMs: null,
  commands: [],
  presence: null,
  commandError: null,

  watch: (sessionId, therapistId) => {
    if (get().sessionId === sessionId) return
    unsubscribeAll()

    set({
      sessionId,
      snapshot: EMPTY_LIVE_SNAPSHOT,
      // Cleared rather than carried over: a trend from a different session on the same chart
      // would be a fabrication.
      trend: [],
      commands: [],
      commandError: null,
      connectedAtMs: Date.now()
    })

    liveSubscription = deps().live.observe(sessionId, (snapshot) => {
      set((state) => ({
        snapshot,
        trend:
          snapshot.sample === null
            ? state.trend
            : appendToTrend(state.trend, snapshot.sample)
      }))
    })

    commandSubscription = deps().commands.observe(sessionId, (commands) => set({ commands }))
    presenceSubscription = deps().presence.observeForTherapist(therapistId, (presence) =>
      set({ presence })
    )
  },

  stopWatching: () => {
    unsubscribeAll()
    set({
      sessionId: null,
      snapshot: EMPTY_LIVE_SNAPSHOT,
      trend: [],
      commands: [],
      presence: null,
      commandError: null,
      connectedAtMs: null
    })
  },

  /**
   * Writes a command and returns. Nothing here waits for it to be carried out — the answer
   * arrives on the command's own status, and progress arrives on the session phase. Blocking
   * the button until "done" would mean deciding what done means, which for a calibration is
   * half a minute away.
   */
  send: async (type, therapistId) => {
    const sessionId = get().sessionId
    if (sessionId === null) return

    set({ commandError: null })
    try {
      await deps().commands.issue(sessionId, type, therapistId)
    } catch (error) {
      set({
        commandError: error instanceof Error ? error.message : 'Could not send the command.'
      })
    }
  }
}))

function unsubscribeAll(): void {
  liveSubscription?.()
  commandSubscription?.()
  presenceSubscription?.()
  liveSubscription = null
  commandSubscription = null
  presenceSubscription = null
}

import { create } from 'zustand'

import type { Unsubscribe } from '@application/ports'
import type { VrPresence } from '@domain/vr'
import { deps } from '../../composition'

/**
 * The headset's view model: which device this console drives, whether it is alive, and whether
 * this console can reach the database at all.
 *
 * The device id is remembered per console rather than per therapist, because the headset is
 * physically in the room with the machine — it is shown on the headset's overlay while idle and
 * typed in here once. There is deliberately no discovery: the presence rules only allow reading
 * a device you already know, so a console cannot enumerate the deployment's headsets.
 */
const DEVICE_ID_KEY = 'vret.vrDeviceId'

interface VrState {
  readonly deviceId: string
  readonly presence: VrPresence | null
  /**
   * `.info/connected`, watched because of Unity's staleness rule: a command that cannot reach
   * the server within a minute of pressing is guaranteed to be refused as stale, so the
   * controls disable while offline instead of queueing presses that are already doomed.
   */
  readonly connected: boolean
  /** The session this console last pointed the headset at. Local memory, not headset state. */
  readonly linkedSessionId: string | null
  readonly linking: boolean
  readonly linkError: string | null

  readonly setDeviceId: (deviceId: string) => void
  /** Registers the session and points the headset at it — the doc's `attachVrSession`. */
  readonly link: (sessionId: string, therapistId: string) => Promise<void>
  readonly watch: () => void
  readonly stopWatching: () => void
}

let presenceSubscription: Unsubscribe | null = null
let connectedSubscription: Unsubscribe | null = null
let watching = false

function watchPresence(
  deviceId: string,
  set: (partial: Partial<VrState>) => void
): void {
  presenceSubscription?.()
  presenceSubscription = null
  if (deviceId === '') {
    set({ presence: null })
    return
  }
  presenceSubscription = deps().vr.observePresence(deviceId, (presence) => set({ presence }))
}

export const useVrStore = create<VrState>((set, get) => ({
  deviceId: localStorage.getItem(DEVICE_ID_KEY) ?? '',
  presence: null,
  connected: true,
  linkedSessionId: null,
  linking: false,
  linkError: null,

  setDeviceId: (deviceId) => {
    const trimmed = deviceId.trim()
    localStorage.setItem(DEVICE_ID_KEY, trimmed)
    // A different headset is a different link: forgetting the old one stops the panel claiming
    // a session is attached to a device it was never pointed at.
    set({ deviceId: trimmed, linkedSessionId: null, linkError: null })
    if (watching) watchPresence(trimmed, set)
  },

  link: async (sessionId, therapistId) => {
    const deviceId = get().deviceId
    if (deviceId === '') return

    set({ linking: true, linkError: null })
    try {
      await deps().vr.attach(deviceId, sessionId, therapistId)
      set({ linkedSessionId: sessionId })
    } catch (error) {
      set({
        linkError: error instanceof Error ? error.message : 'Could not link the headset.'
      })
    } finally {
      set({ linking: false })
    }
  },

  watch: () => {
    if (watching) return
    watching = true
    watchPresence(get().deviceId, set)
    connectedSubscription = deps().vr.observeConnected((connected) => set({ connected }))
  },

  stopWatching: () => {
    watching = false
    presenceSubscription?.()
    connectedSubscription?.()
    presenceSubscription = null
    connectedSubscription = null
    set({ presence: null })
  }
}))

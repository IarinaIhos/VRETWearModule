import { create } from 'zustand'

import type { Alert, BiometricSample } from '@domain/biometrics'
import type { DevicePresence } from '@domain/clinic'
import type { PhoneCommand, PhoneCommandType } from '@domain/command'
import { appendToTrend, EMPTY_LIVE_SNAPSHOT, type LiveSnapshot } from '@domain/live'
import type { Session } from '@domain/session'
import type { VrCommand, VrCommandRequest } from '@domain/vr'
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
  /**
   * The session document, followed alongside the live channel.
   *
   * The live channel carries what is happening; the document carries what it is being judged
   * against — the baseline written at calibration, and the start time the session clock counts
   * from. Neither view is complete without the other.
   */
  readonly session: Session | null
  readonly snapshot: LiveSnapshot
  readonly trend: readonly BiometricSample[]
  /**
   * Every breach seen while this console has been watching, newest first.
   *
   * The live channel carries only the most recent one — it is overwritten like everything else
   * there — so a therapist who looked away would lose the earlier breaches entirely. Keeping
   * them here means the panel can show what has happened, not just what is happening.
   */
  readonly alerts: readonly Alert[]
  readonly connectedAtMs: number | null
  /**
   * Each device's commands arrive on their own feed. Keeping them apart here is what lets the
   * phone's controls and the headset's panel each report their own device without filtering
   * the other's traffic out of a shared list.
   */
  readonly phoneCommands: readonly PhoneCommand[]
  readonly vrCommands: readonly VrCommand[]
  readonly presence: DevicePresence | null
  readonly commandError: string | null
  /** The headset's own error surface — reported in its panel, not the session banner. */
  readonly vrCommandError: string | null

  /**
   * Presence is watched for the whole signed-in session, not only while a live view is open:
   * the header reports it everywhere, and a therapist should learn the phone died before they
   * walk a patient into a headset.
   */
  readonly watchPresence: (therapistId: string) => void
  readonly watch: (sessionId: string) => void
  readonly stopWatching: () => void
  /**
   * Sign-out teardown, which `stopWatching` deliberately is not.
   *
   * Presence survives leaving a live view because it belongs to the therapist rather than the
   * session — but it does not survive the therapist leaving. This is the only place that
   * unsubscribes it.
   */
  readonly reset: () => void
  readonly sendPhone: (type: PhoneCommandType, therapistId: string) => Promise<void>
  readonly sendVr: (request: VrCommandRequest, therapistId: string) => Promise<void>
}

let liveSubscription: Unsubscribe | null = null
let phoneCommandSubscription: Unsubscribe | null = null
let vrCommandSubscription: Unsubscribe | null = null
let presenceSubscription: Unsubscribe | null = null
let sessionSubscription: Unsubscribe | null = null

export const useLiveStore = create<LiveState>((set, get) => ({
  sessionId: null,
  session: null,
  snapshot: EMPTY_LIVE_SNAPSHOT,
  trend: [],
  alerts: [],
  connectedAtMs: null,
  phoneCommands: [],
  vrCommands: [],
  presence: null,
  commandError: null,
  vrCommandError: null,

  watchPresence: (therapistId) => {
    presenceSubscription?.()
    presenceSubscription = deps().presence.observeForTherapist(therapistId, (presence) =>
      set({ presence })
    )
  },

  watch: (sessionId) => {
    if (get().sessionId === sessionId) return
    unsubscribeSession()

    set({
      sessionId,
      session: null,
      snapshot: EMPTY_LIVE_SNAPSHOT,
      // Cleared rather than carried over: a trend from a different session on the same chart
      // would be a fabrication.
      trend: [],
      alerts: [],
      phoneCommands: [],
      vrCommands: [],
      commandError: null,
      vrCommandError: null,
      connectedAtMs: Date.now()
    })

    liveSubscription = deps().live.observe(sessionId, (snapshot) => {
      set((state) => ({
        snapshot,
        trend:
          snapshot.sample === null
            ? state.trend
            : appendToTrend(state.trend, snapshot.sample),
        // The channel republishes on every field change, so the same breach arrives many times.
        // Keyed on its timestamp, which is when it fired rather than when it was received.
        alerts: accumulate(state.alerts, snapshot.lastAlert)
      }))
    })

    phoneCommandSubscription = deps().phoneCommands.observe(sessionId, (phoneCommands) =>
      set({ phoneCommands })
    )
    vrCommandSubscription = deps().vrCommands.observe(sessionId, (vrCommands) =>
      set({ vrCommands })
    )
    sessionSubscription = deps().sessions.observe(sessionId, (session) => set({ session }))
  },

  stopWatching: () => {
    unsubscribeSession()
    set({
      sessionId: null,
      session: null,
      snapshot: EMPTY_LIVE_SNAPSHOT,
      trend: [],
      alerts: [],
      phoneCommands: [],
      vrCommands: [],
      commandError: null,
      vrCommandError: null,
      connectedAtMs: null
    })
  },

  reset: () => {
    unsubscribeSession()
    presenceSubscription?.()
    presenceSubscription = null
    set({
      sessionId: null,
      session: null,
      snapshot: EMPTY_LIVE_SNAPSHOT,
      trend: [],
      alerts: [],
      phoneCommands: [],
      vrCommands: [],
      presence: null,
      commandError: null,
      vrCommandError: null,
      connectedAtMs: null
    })
  },

  /**
   * Writes a command and returns. Nothing here waits for it to be carried out — the answer
   * arrives on the command's own status, and progress arrives on the session phase. Blocking
   * the button until "done" would mean deciding what done means, which for a calibration is
   * half a minute away.
   */
  sendPhone: async (type, therapistId) => {
    const sessionId = get().sessionId
    if (sessionId === null) return

    set({ commandError: null })
    try {
      await deps().phoneCommands.issue(sessionId, type, therapistId)
    } catch (error) {
      set({
        commandError: error instanceof Error ? error.message : 'Could not send the command.'
      })
    }
  },

  sendVr: async (request, therapistId) => {
    const sessionId = get().sessionId
    if (sessionId === null) return

    set({ vrCommandError: null })
    try {
      await deps().vrCommands.issue(sessionId, request, therapistId)
    } catch (error) {
      set({
        vrCommandError: error instanceof Error ? error.message : 'Could not send the command.'
      })
    }
  }
}))

/** Newest first, and never the same breach twice. */
function accumulate(existing: readonly Alert[], latest: Alert | null): readonly Alert[] {
  if (latest === null || latest.level === 'NONE') return existing
  if (existing.some((a) => a.timestampMs === latest.timestampMs && a.metric === latest.metric)) {
    return existing
  }
  return [latest, ...existing]
}

/** Presence deliberately survives this — it belongs to the signed-in therapist, not a session. */
function unsubscribeSession(): void {
  liveSubscription?.()
  phoneCommandSubscription?.()
  vrCommandSubscription?.()
  sessionSubscription?.()
  liveSubscription = null
  phoneCommandSubscription = null
  vrCommandSubscription = null
  sessionSubscription = null
}

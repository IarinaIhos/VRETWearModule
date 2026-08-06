import { create } from 'zustand'

import type { Patient } from '@domain/clinic'
import type { Session, SessionReport } from '@domain/session'
import { deps } from '../../composition'

/**
 * Navigation and the clinical read model.
 *
 * Routing is a discriminated union rather than a router library: the console has a handful of
 * views and no URLs to be addressable by, so a dependency that exists to map paths to
 * components would be carrying weight it never earns here.
 */
export type View =
  | { readonly name: 'patients' }
  | { readonly name: 'patient'; readonly patientId: string }
  | { readonly name: 'session'; readonly sessionId: string }
  /** Always carries its session: a live view with no named patient is not a clinical view. */
  | { readonly name: 'live'; readonly sessionId: string }

interface ClinicState {
  readonly view: View
  readonly patients: readonly Patient[]
  readonly selectedPatient: Patient | null
  readonly sessions: readonly Session[]
  readonly report: SessionReport | null
  readonly isLoading: boolean
  readonly error: string | null
  /**
   * The session the therapist's phone is bound to.
   *
   * Seeded from the therapist record at sign-in and updated when this console starts a session.
   * Not yet a live subscription, so a session started from another console would not appear
   * here until reload — worth turning into a document listener once more than one console is
   * realistic.
   */
  readonly activeSessionId: string
  /**
   * Which patient the bound session belongs to, when known.
   *
   * Not derivable from the session history list: a session that has been created but not yet
   * started carries no `startedAt`, so it is absent from that ordered query entirely. Empty
   * when the console was reopened mid-session and has only the id from the therapist record.
   */
  readonly activeSessionPatientId: string

  readonly loadPatients: (therapistId: string) => Promise<void>
  readonly openPatient: (patient: Patient, therapistId: string) => Promise<void>
  readonly openSession: (sessionId: string) => Promise<void>
  readonly openLive: (sessionId: string) => void
  readonly startSession: (patient: Patient, therapistId: string) => Promise<void>
  readonly watchBinding: (therapistId: string) => void
  readonly back: () => void
}

let bindingSubscription: (() => void) | null = null
let boundSessionSubscription: (() => void) | null = null

export const useClinicStore = create<ClinicState>((set, get) => ({
  view: { name: 'patients' },
  patients: [],
  selectedPatient: null,
  sessions: [],
  report: null,
  isLoading: false,
  error: null,
  activeSessionId: '',
  activeSessionPatientId: '',

  loadPatients: async (therapistId) => {
    set({ isLoading: true, error: null })
    try {
      const patients = await deps().patients.listForTherapist(therapistId)
      set({ patients })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  openPatient: async (patient, therapistId) => {
    set({
      view: { name: 'patient', patientId: patient.id },
      selectedPatient: patient,
      sessions: [],
      isLoading: true,
      error: null
    })
    try {
      const sessions = await deps().sessions.listForPatient(patient.id, therapistId)
      set({ sessions })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  openSession: async (sessionId) => {
    set({ view: { name: 'session', sessionId }, report: null, isLoading: true, error: null })
    try {
      const report = await deps().sessions.loadReport(sessionId)
      set({ report })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  openLive: (sessionId) => set({ view: { name: 'live', sessionId }, error: null }),

  /**
   * Follows `activeSessionId` and resolves which patient it belongs to.
   *
   * The owning patient cannot be read from the session history list: a session that has been
   * created but not started has no `startedAt`, so it is absent from that ordered query. It has
   * to come from the session document itself.
   */
  watchBinding: (therapistId) => {
    bindingSubscription?.()
    bindingSubscription = deps().sessions.observeActiveSession(therapistId, (sessionId) => {
      boundSessionSubscription?.()
      boundSessionSubscription = null

      if (sessionId === null) {
        set({ activeSessionId: '', activeSessionPatientId: '' })
        return
      }

      set({ activeSessionId: sessionId })
      boundSessionSubscription = deps().sessions.observe(sessionId, (session) =>
        set({ activeSessionPatientId: session?.patientId ?? '' })
      )
    })
  },

  /**
   * Creates a session for this patient and points the phone at it.
   *
   * Two writes, deliberately in this order: the session document must exist before anything
   * binds to it, or the phone would read `activeSessionId`, find no such session, and refuse to
   * bind — leaving a therapist looking at a live view that can never fill.
   */
  startSession: async (patient, therapistId) => {
    set({ isLoading: true, error: null })
    try {
      const sessionId = await deps().sessions.create(patient.id, therapistId)
      await deps().sessions.setActiveSession(therapistId, sessionId)
      set({
        activeSessionId: sessionId,
        activeSessionPatientId: patient.id,
        view: { name: 'live', sessionId },
        selectedPatient: patient
      })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  back: () => {
    const { view, selectedPatient } = get()
    if ((view.name === 'session' || view.name === 'live') && selectedPatient !== null) {
      set({ view: { name: 'patient', patientId: selectedPatient.id }, report: null })
    } else {
      set({ view: { name: 'patients' }, selectedPatient: null, sessions: [], report: null })
    }
  }
}))

/**
 * A missing composite index is the failure most likely to show up here, and Firestore reports
 * it with a console link rather than anything a user could act on. Surfacing the raw message is
 * deliberate during development — it is the one error where the text is genuinely the fix.
 */
function describe(error: unknown): string {
  return error instanceof Error ? error.message : 'Could not load data.'
}

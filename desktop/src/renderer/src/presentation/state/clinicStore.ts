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

interface ClinicState {
  readonly view: View
  readonly patients: readonly Patient[]
  readonly selectedPatient: Patient | null
  readonly sessions: readonly Session[]
  readonly report: SessionReport | null
  readonly isLoading: boolean
  readonly error: string | null

  readonly loadPatients: (therapistId: string) => Promise<void>
  readonly openPatient: (patient: Patient, therapistId: string) => Promise<void>
  readonly openSession: (sessionId: string) => Promise<void>
  readonly back: () => void
}

export const useClinicStore = create<ClinicState>((set, get) => ({
  view: { name: 'patients' },
  patients: [],
  selectedPatient: null,
  sessions: [],
  report: null,
  isLoading: false,
  error: null,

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

  back: () => {
    const { view, selectedPatient } = get()
    if (view.name === 'session' && selectedPatient !== null) {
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

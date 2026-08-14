import { create } from 'zustand'

import type { Unsubscribe } from '@application/ports'
import type { PatientNote, SessionNote } from '@domain/note'
import { deps } from '../../composition'

interface NotesState {
  readonly patientNotes: readonly PatientNote[]
  readonly sessionNotes: readonly SessionNote[]

  readonly watchPatient: (patientId: string) => void
  readonly watchSession: (sessionId: string) => void
  readonly stopWatchingSession: () => void
  /** Sign-out teardown: notes are clinical text about a named patient and must not outlast it. */
  readonly reset: () => void
  readonly addPatientNote: (
    patientId: string,
    text: string,
    author: { readonly id: string; readonly name: string }
  ) => Promise<void>
  readonly addSessionNote: (
    sessionId: string,
    text: string,
    elapsedMs: number | null,
    author: { readonly id: string; readonly name: string }
  ) => Promise<void>
}

let patientSubscription: Unsubscribe | null = null
let sessionSubscription: Unsubscribe | null = null

export const useNotesStore = create<NotesState>((set) => ({
  patientNotes: [],
  sessionNotes: [],

  watchPatient: (patientId) => {
    patientSubscription?.()
    set({ patientNotes: [] })
    patientSubscription = deps().notes.observePatientNotes(patientId, (patientNotes) =>
      set({ patientNotes })
    )
  },

  watchSession: (sessionId) => {
    sessionSubscription?.()
    set({ sessionNotes: [] })
    sessionSubscription = deps().notes.observeSessionNotes(sessionId, (sessionNotes) =>
      set({ sessionNotes })
    )
  },

  stopWatchingSession: () => {
    sessionSubscription?.()
    sessionSubscription = null
    set({ sessionNotes: [] })
  },

  reset: () => {
    patientSubscription?.()
    sessionSubscription?.()
    patientSubscription = null
    sessionSubscription = null
    set({ patientNotes: [], sessionNotes: [] })
  },

  addPatientNote: async (patientId, text, author) => {
    await deps().notes.addPatientNote(patientId, text, author)
  },

  addSessionNote: async (sessionId, text, elapsedMs, author) => {
    await deps().notes.addSessionNote(sessionId, text, elapsedMs, author)
  }
}))

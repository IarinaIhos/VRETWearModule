import { create } from 'zustand'

import type { Therapist } from '@domain/clinic'
import { deps } from '../../composition'
import { useClinicStore } from './clinicStore'
import { useLiveStore } from './liveStore'
import { useNotesStore } from './notesStore'

/**
 * Authentication view model.
 *
 * `status` starts as `restoring` rather than `signedOut` deliberately: the persisted session
 * arrives asynchronously, and showing the sign-in form first would make an already-signed-in
 * console flash a login screen on every launch.
 */
export type AuthStatus = 'restoring' | 'signedOut' | 'signedIn'

interface AuthState {
  readonly status: AuthStatus
  readonly therapist: Therapist | null
  readonly error: string | null
  readonly isBusy: boolean
  readonly start: () => void
  readonly signIn: (email: string, password: string) => Promise<void>
  readonly signOut: () => Promise<void>
}

export const useAuthStore = create<AuthState>((set) => ({
  status: 'restoring',
  therapist: null,
  error: null,
  isBusy: false,

  start: () => {
    try {
      deps().auth.observeTherapist((therapist) => {
        /*
         * Clearing here rather than inside `signOut` is deliberate: this observer sees every way
         * a session can end, including the ones no button was pressed for — a revoked account,
         * an expired refresh token, a sign-out performed on another window of the same profile.
         * Tying the teardown to the button would leave a clinical record on screen in exactly
         * the cases where the credentials to read it have already gone.
         */
        if (therapist === null) clearClinicalState()

        set(
          therapist === null
            ? { status: 'signedOut', therapist: null }
            : { status: 'signedIn', therapist, error: null }
        )
      })
    } catch (error) {
      // Almost always missing Firebase configuration. Thrown from an effect it would leave a
      // blank window and a message only in DevTools - which is the silent failure this whole
      // system is built to avoid.
      set({
        status: 'signedOut',
        error: error instanceof Error ? error.message : 'Could not reach Firebase.'
      })
    }
  },

  signIn: async (email, password) => {
    set({ isBusy: true, error: null })
    try {
      await deps().auth.signIn(email, password)
      // The observer set above delivers the signed-in state, so nothing is set here.
    } catch (error) {
      set({ error: error instanceof Error ? error.message : 'Sign-in failed.' })
    } finally {
      set({ isBusy: false })
    }
  },

  /**
   * A sign-out that fails must say so.
   *
   * Firebase clears the local session before it reaches the network, so this rarely throws — but
   * when it does, swallowing it would leave a clinician believing they had signed out of a
   * console still showing a patient record.
   */
  signOut: async () => {
    set({ isBusy: true })
    try {
      await deps().auth.signOut()
    } catch (error) {
      set({ error: error instanceof Error ? error.message : 'Could not sign out.' })
    } finally {
      set({ isBusy: false })
    }
  }
}))

/**
 * Empties every store holding patient data and stops every listener reading it.
 *
 * Listed explicitly rather than looped over: each of these is a store that knows how to take
 * itself apart, and a registry of resettable stores would hide the one thing worth being able
 * to check by eye — that nothing carrying clinical data was left off the list.
 */
function clearClinicalState(): void {
  useClinicStore.getState().reset()
  useLiveStore.getState().reset()
  useNotesStore.getState().reset()
}

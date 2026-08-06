import { create } from 'zustand'

import type { Therapist } from '@domain/clinic'
import { deps } from '../../composition'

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

  signOut: async () => {
    await deps().auth.signOut()
  }
}))

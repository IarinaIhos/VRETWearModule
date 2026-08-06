import {
  onAuthStateChanged,
  signInWithEmailAndPassword,
  signOut,
  type User
} from 'firebase/auth'
import { doc, getDoc, serverTimestamp, setDoc, Timestamp } from 'firebase/firestore'

import type { AuthGateway, Unsubscribe } from '@application/ports'
import type { Therapist } from '@domain/clinic'

import { firebaseAuth, firestore } from './firebase'

const THERAPISTS = 'therapists'

/**
 * Therapist authentication, and the profile document that hangs off it.
 *
 * Only therapists authenticate. Both the phone and this console sign in as the same clinician —
 * the phone is a clinical instrument operated by the therapist, not a patient device, which is
 * also why it is safe for it to hold write access to the record.
 */
export class FirebaseAuthGateway implements AuthGateway {
  observeTherapist(listener: (therapist: Therapist | null) => void): Unsubscribe {
    return onAuthStateChanged(firebaseAuth(), (user) => {
      if (user === null) {
        listener(null)
        return
      }
      void this.loadProfile(user).then(listener)
    })
  }

  async signIn(email: string, password: string): Promise<Therapist> {
    try {
      const credential = await signInWithEmailAndPassword(
        firebaseAuth(),
        email.trim(),
        password
      )
      return await this.loadProfile(credential.user)
    } catch (error) {
      throw new Error(friendlyMessage(error))
    }
  }

  async signOut(): Promise<void> {
    await signOut(firebaseAuth())
  }

  /**
   * Reads `therapists/{uid}`, refreshing `lastSeenAt`.
   *
   * The document is created by whichever client signs in first — usually the phone at
   * deployment. Merged rather than overwritten so the console never clobbers a profile the
   * phone wrote.
   */
  private async loadProfile(user: User): Promise<Therapist> {
    const reference = doc(firestore(), THERAPISTS, user.uid)
    const snapshot = await getDoc(reference)
    const data = snapshot.data()

    await setDoc(reference, { lastSeenAt: serverTimestamp() }, { merge: true })

    return {
      id: user.uid,
      email: user.email ?? '',
      displayName:
        (data?.['displayName'] as string | undefined) ??
        user.displayName ??
        user.email?.split('@')[0] ??
        '',
      organisation: (data?.['organisation'] as string | undefined) ?? '',
      createdAtMs: millisOf(data?.['createdAt']),
      lastSeenAtMs: Date.now(),
      activeSessionId: (data?.['activeSessionId'] as string | undefined) ?? ''
    }
  }
}

function millisOf(value: unknown): number {
  return value instanceof Timestamp ? value.toMillis() : 0
}

/**
 * Firebase's messages name internal error codes. A therapist mid-session should not have to
 * read `auth/invalid-login-credentials` to learn they mistyped a password.
 */
function friendlyMessage(error: unknown): string {
  const code = typeof error === 'object' && error !== null && 'code' in error
    ? String((error as { code: unknown }).code)
    : ''

  if (code.includes('invalid-credential') || code.includes('invalid-login')) {
    return 'Incorrect email or password.'
  }
  if (code.includes('user-not-found')) return 'No account exists for that email.'
  if (code.includes('too-many-requests')) return 'Too many attempts. Try again shortly.'
  if (code.includes('network-request-failed')) return 'No network connection.'
  return error instanceof Error ? error.message : 'Sign-in failed.'
}

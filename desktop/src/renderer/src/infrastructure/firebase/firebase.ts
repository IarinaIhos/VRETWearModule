import { initializeApp, type FirebaseApp } from 'firebase/app'
import { getAuth, type Auth } from 'firebase/auth'
import { forceWebSockets, getDatabase, type Database } from 'firebase/database'
import { getFirestore, type Firestore } from 'firebase/firestore'

/**
 * Single point of Firebase initialisation for the renderer.
 *
 * Configuration comes from environment variables rather than a committed file. Firebase web
 * config is not secret — security rules are what protect the data, not obscurity of the API
 * key — but it is per-project and does not belong in version control.
 */

function required(name: string): string {
  const value = import.meta.env[name] as string | undefined
  if (value === undefined || value === '') {
    throw new Error(
      `Missing ${name}. Copy desktop/.env.example to desktop/.env.local and fill it in from ` +
        `the Firebase console (Project settings → Your apps → Web).`
    )
  }
  return value
}

let cached: {
  app: FirebaseApp
  auth: Auth
  firestore: Firestore
  database: Database
} | null = null

function services(): NonNullable<typeof cached> {
  if (cached !== null) return cached

  const app = initializeApp({
    apiKey: required('VITE_FIREBASE_API_KEY'),
    authDomain: required('VITE_FIREBASE_AUTH_DOMAIN'),
    projectId: required('VITE_FIREBASE_PROJECT_ID'),
    storageBucket: required('VITE_FIREBASE_STORAGE_BUCKET'),
    messagingSenderId: required('VITE_FIREBASE_MESSAGING_SENDER_ID'),
    appId: required('VITE_FIREBASE_APP_ID'),
    databaseURL: required('VITE_FIREBASE_DATABASE_URL')
  })

  /*
   * Websockets only, for the Realtime Database.
   *
   * Its client does not speak one protocol. Alongside the websocket it keeps a long-polling
   * transport, and that transport is not an XHR — it works by injecting a `<script>` element
   * pointing at the database host, which the content security policy judges under `script-src`
   * rather than `connect-src`. Admitting Firebase's endpoints as somewhere this application may
   * *connect* therefore does not admit them as somewhere it may load *code from*, and the
   * policy correctly refused: `Refused to load the script 'https://…firebasedatabase.app…'`.
   *
   * The failure that produced was silent and total. Every subscription stayed empty and every
   * write hung unresolved, so the console reported no relay phone, an empty live channel and a
   * session it could not register — three unrelated-looking faults with one cause, none of them
   * naming it.
   *
   * Fixed here rather than by widening `script-src`, because the alternative is granting a
   * renderer that handles Article 9 health data permission to execute remote code, in order to
   * enable a fallback that exists for browsers this application does not run in. The websocket
   * is the transport this was always meant to use; this only stops it shopping for another.
   */
  forceWebSockets()

  cached = {
    app,
    auth: getAuth(app),
    firestore: getFirestore(app),
    database: getDatabase(app)
  }
  return cached
}

export const firebaseAuth = (): Auth => services().auth
export const firestore = (): Firestore => services().firestore
export const realtimeDatabase = (): Database => services().database

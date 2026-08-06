import {
  addDoc,
  collection,
  doc,
  getDoc,
  getDocs,
  onSnapshot,
  orderBy,
  query,
  serverTimestamp,
  setDoc,
  Timestamp,
  where
} from 'firebase/firestore'

import type { SessionRepository, Unsubscribe } from '@application/ports'
import type { Alert, BiometricSample } from '@domain/biometrics'
import type { Session, SessionReport } from '@domain/session'

import { firestore } from './firebase'
import { toAlert, toSampleChunk, toSession } from './mappers'

const SESSIONS = 'sessions'
const THERAPISTS = 'therapists'
const SAMPLE_CHUNKS = 'sampleChunks'
const ALERTS = 'alerts'

export class FirestoreSessionRepository implements SessionRepository {
  /**
   * Needs the `patientId ASC, therapistId ASC, startedAt DESC` composite index.
   *
   * The `therapistId` constraint is what makes this readable at all. Firestore evaluates rules
   * against a query without running it, so a query it cannot prove is safe is refused outright
   * — filtering on `patientId` alone returns `permission-denied`, not a filtered result.
   */
  async listForPatient(
    patientId: string,
    therapistId: string
  ): Promise<readonly Session[]> {
    const snapshot = await getDocs(
      query(
        collection(firestore(), SESSIONS),
        where('patientId', '==', patientId),
        where('therapistId', '==', therapistId),
        orderBy('startedAt', 'desc')
      )
    )
    return snapshot.docs.map(toSession)
  }

  observe(sessionId: string, listener: (session: Session | null) => void): Unsubscribe {
    return onSnapshot(
      doc(firestore(), SESSIONS, sessionId),
      (snapshot) => listener(snapshot.exists() ? toSession(snapshot) : null),
      () => listener(null)
    )
  }

  /**
   * Reads the chunked history and flattens it into one ordered series.
   *
   * The chunking exists so a 30 minute session costs 60 reads instead of 1,800; rebuilding the
   * flat series here is the price of that, paid once when a report is opened rather than
   * continuously during the session. Charts want a single array, so this is where it belongs -
   * not in the presentation layer, and certainly not in the storage shape.
   */
  async loadReport(sessionId: string): Promise<SessionReport> {
    const sessionRef = doc(firestore(), SESSIONS, sessionId)
    const [sessionSnapshot, chunkSnapshot, alertSnapshot] = await Promise.all([
      getDoc(sessionRef),
      getDocs(query(collection(sessionRef, SAMPLE_CHUNKS), orderBy('fromMs', 'asc'))),
      getDocs(query(collection(sessionRef, ALERTS), orderBy('t', 'asc')))
    ])

    if (!sessionSnapshot.exists()) {
      throw new Error(`Session ${sessionId} does not exist.`)
    }

    const samples: BiometricSample[] = chunkSnapshot.docs
      .map(toSampleChunk)
      .flatMap((chunk) => chunk.samples)
      // Chunks are ordered, but a phone that reconnected after a dropout can flush one out of
      // sequence. Sorting by reading time makes the series correct regardless of write order.
      .sort((a, b) => a.timestampMs - b.timestampMs)

    const alerts: Alert[] = alertSnapshot.docs
      .map((snapshot) => toAlert(snapshot.data()))
      .filter((alert): alert is Alert => alert !== null)

    return { session: toSession(sessionSnapshot), samples, alerts }
  }

  /**
   * Creates the session document.
   *
   * The phone writes an identical shape, because until the console existed it had to create its
   * own sessions to be testable. Both converge on the same document, which is why nothing on
   * the phone changes when the console takes this over.
   */
  async create(patientId: string, therapistId: string): Promise<string> {
    const now = Timestamp.now()
    const created = await addDoc(collection(firestore(), SESSIONS), {
      patientId,
      therapistId,
      status: 'created',
      createdAt: now,
      updatedAt: now
    })
    return created.id
  }

  /**
   * Points the therapist's phone at a session.
   *
   * This single field is the entire binding mechanism: the phone watches it and follows,
   * which is what lets a device nobody touches be moved between sessions.
   */
  async setActiveSession(therapistId: string, sessionId: string | null): Promise<void> {
    await setDoc(
      doc(firestore(), THERAPISTS, therapistId),
      { activeSessionId: sessionId ?? '', lastSeenAt: serverTimestamp() },
      { merge: true }
    )
  }

  observeActiveSession(
    therapistId: string,
    listener: (sessionId: string | null) => void
  ): Unsubscribe {
    return onSnapshot(
      doc(firestore(), THERAPISTS, therapistId),
      (snapshot) => {
        const value = snapshot.data()?.['activeSessionId']
        listener(typeof value === 'string' && value !== '' ? value : null)
      },
      () => listener(null)
    )
  }
}

import {
  addDoc,
  collection,
  onSnapshot,
  orderBy,
  query,
  Timestamp,
  type DocumentData,
  type QueryDocumentSnapshot
} from 'firebase/firestore'

import type { NotesRepository, Unsubscribe } from '@application/ports'
import type { PatientNote, SessionNote } from '@domain/note'

import { firestore } from './firebase'
import { millis } from './mappers'

const PATIENTS = 'patients'
const SESSIONS = 'sessions'
const NOTES = 'notes'

/**
 * Notes as append-only subcollections, matching how the rest of the audit trail already works.
 *
 * Nothing here updates or deletes. A clinical note that can be silently rewritten is not a
 * record — if something needs correcting, the correction is another note.
 */
export class FirestoreNotesRepository implements NotesRepository {
  observePatientNotes(
    patientId: string,
    listener: (notes: readonly PatientNote[]) => void
  ): Unsubscribe {
    return onSnapshot(
      query(
        collection(firestore(), PATIENTS, patientId, NOTES),
        orderBy('writtenAt', 'desc')
      ),
      (snapshot) => listener(snapshot.docs.map(toPatientNote)),
      () => listener([])
    )
  }

  async addPatientNote(
    patientId: string,
    text: string,
    author: { readonly id: string; readonly name: string }
  ): Promise<void> {
    const trimmed = text.trim()
    if (trimmed === '') return

    await addDoc(collection(firestore(), PATIENTS, patientId, NOTES), {
      text: trimmed,
      authorId: author.id,
      authorName: author.name,
      writtenAt: Timestamp.now()
    })
  }

  observeSessionNotes(
    sessionId: string,
    listener: (notes: readonly SessionNote[]) => void
  ): Unsubscribe {
    return onSnapshot(
      query(
        collection(firestore(), SESSIONS, sessionId, NOTES),
        orderBy('writtenAt', 'asc')
      ),
      (snapshot) => listener(snapshot.docs.map(toSessionNote)),
      () => listener([])
    )
  }

  /**
   * [elapsedMs] is null for a closing note written after the session ended. Both clocks are
   * stored: elapsed places the note against the charts, wall clock records when it was actually
   * written and does not depend on a `startedAt` that pausing makes ambiguous.
   */
  async addSessionNote(
    sessionId: string,
    text: string,
    elapsedMs: number | null,
    author: { readonly id: string; readonly name: string }
  ): Promise<void> {
    const trimmed = text.trim()
    if (trimmed === '') return

    await addDoc(collection(firestore(), SESSIONS, sessionId, NOTES), {
      text: trimmed,
      authorId: author.id,
      authorName: author.name,
      writtenAt: Timestamp.now(),
      elapsedMs
    })
  }
}

function toPatientNote(snapshot: QueryDocumentSnapshot<DocumentData>): PatientNote {
  const data = snapshot.data()
  return {
    id: snapshot.id,
    text: typeof data['text'] === 'string' ? data['text'] : '',
    authorId: typeof data['authorId'] === 'string' ? data['authorId'] : '',
    authorName: typeof data['authorName'] === 'string' ? data['authorName'] : 'Unknown',
    writtenAtMs: millis(data['writtenAt'])
  }
}

function toSessionNote(snapshot: QueryDocumentSnapshot<DocumentData>): SessionNote {
  const data = snapshot.data()
  const elapsed = data['elapsedMs']
  return {
    id: snapshot.id,
    text: typeof data['text'] === 'string' ? data['text'] : '',
    authorId: typeof data['authorId'] === 'string' ? data['authorId'] : '',
    authorName: typeof data['authorName'] === 'string' ? data['authorName'] : 'Unknown',
    writtenAtMs: millis(data['writtenAt']),
    elapsedMs: typeof elapsed === 'number' ? elapsed : null
  }
}

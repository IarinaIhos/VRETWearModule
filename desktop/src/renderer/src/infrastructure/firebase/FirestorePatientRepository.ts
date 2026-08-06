import {
  collection,
  doc,
  getDocs,
  onSnapshot,
  orderBy,
  query,
  where
} from 'firebase/firestore'

import type { PatientRepository, Unsubscribe } from '@application/ports'
import type { Patient } from '@domain/clinic'

import { firestore } from './firebase'
import { toPatient } from './mappers'

const PATIENTS = 'patients'

/**
 * Reads the therapist's own patients.
 *
 * Patients are top-level documents referencing their therapist rather than nested beneath one.
 * That is what makes transfer a single field change instead of a recursive copy of every
 * session — and it is why this is a `where` query rather than a subcollection read.
 */
export class FirestorePatientRepository implements PatientRepository {
  /**
   * Ordered most-recently-updated first, served by the `therapistId ASC, updatedAt DESC`
   * composite index. Without that index this fails outright with a link to create it, rather
   * than quietly returning partial results.
   */
  async listForTherapist(therapistId: string): Promise<readonly Patient[]> {
    const snapshot = await getDocs(
      query(
        collection(firestore(), PATIENTS),
        where('therapistId', '==', therapistId),
        orderBy('updatedAt', 'desc')
      )
    )
    return snapshot.docs.map(toPatient)
  }

  observe(patientId: string, listener: (patient: Patient | null) => void): Unsubscribe {
    return onSnapshot(
      doc(firestore(), PATIENTS, patientId),
      (snapshot) => listener(snapshot.exists() ? toPatient(snapshot) : null),
      () => listener(null)
    )
  }
}

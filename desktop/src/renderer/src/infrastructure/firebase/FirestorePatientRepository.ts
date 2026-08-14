import {
  collection,
  doc,
  getDoc,
  getDocs,
  onSnapshot,
  orderBy,
  query,
  setDoc,
  Timestamp,
  where
} from 'firebase/firestore'

import type { PatientCreated, PatientRepository, Unsubscribe } from '@application/ports'
import type { Patient, PatientDraft, PatientIdentity } from '@domain/clinic'

import { firestore } from './firebase'
import { millis, toPatient } from './mappers'

const PATIENTS = 'patients'
const IDENTITY = 'identity'
const PROFILE = 'profile'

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

  /**
   * Writes the patient, then their identity — in that order, and not as a batch.
   *
   * A batch would be the obvious choice, since the two documents are only fully meaningful
   * together. It cannot be used: the rule guarding `identity/{doc}` calls `get()` on the parent
   * patient to check ownership, and rules evaluate a batched write against the database as it
   * was *before* the batch. The patient would not exist yet, the ownership check would find
   * nothing, and the whole commit would be denied.
   *
   * So the patient goes first and is awaited, which makes it visible to the rule that guards the
   * identity. The cost is that the identity write can fail alone, leaving a patient with no
   * identifying record — the recoverable direction of the two, and the caller is told.
   *
   * `Timestamp.now()` rather than `serverTimestamp()`, matching the session repository. The
   * sentinel resolves server-side and reads back as null until it does, so returning a patient
   * built with one would hand the caller a record with no creation date to display. Client clock
   * skew is not a concern here: these timestamps order a caseload, they do not align biometric
   * readings.
   */
  async create(draft: PatientDraft, therapistId: string): Promise<PatientCreated> {
    const now = Timestamp.now()
    const reference = doc(collection(firestore(), PATIENTS))

    const patientCode = draft.patientCode.trim()
    const clinical = {
      phobiaType: draft.clinical.phobiaType.trim(),
      diagnosisNotes: draft.clinical.diagnosisNotes.trim(),
      treatmentGoals: draft.clinical.treatmentGoals.trim()
    }

    // Not caught: if this fails, nothing was created and the caller should hear about it as an
    // error rather than as a patient it is expected to display.
    await setDoc(reference, {
      therapistId,
      patientCode,
      status: 'active',
      clinical,
      createdAt: now,
      updatedAt: now
    })

    const patient: Patient = {
      id: reference.id,
      patientCode,
      status: 'active',
      clinical,
      createdAtMs: now.toMillis(),
      updatedAtMs: now.toMillis()
    }

    if (draft.identity === null) return { patient, identityProblem: null }

    const identity = draft.identity
    try {
      await setDoc(doc(reference, IDENTITY, PROFILE), {
        firstName: identity.firstName.trim(),
        lastName: identity.lastName.trim(),
        email: identity.email.trim(),
        phone: identity.phone.trim(),
        // Absent rather than epoch-zero: a missing field reads back as "not recorded", where a
        // 1970 date would be shown to a clinician as though someone had entered it.
        ...(identity.dateOfBirthMs === 0
          ? {}
          : { dateOfBirth: Timestamp.fromMillis(identity.dateOfBirthMs) }),
        createdAt: now,
        updatedAt: now
      })
      return { patient, identityProblem: null }
    } catch (cause) {
      return {
        patient,
        identityProblem: cause instanceof Error ? cause.message : 'The write was refused.'
      }
    }
  }

  /**
   * `identity/profile` — a fixed document id, not a query.
   *
   * There is exactly one identity per patient, so the path is known and nothing has to be
   * searched. That also means a request for it is unambiguous in the audit trail: this read
   * happened because a clinician asked to see who the patient is.
   */
  async loadIdentity(patientId: string): Promise<PatientIdentity | null> {
    const snapshot = await getDoc(doc(firestore(), PATIENTS, patientId, IDENTITY, PROFILE))
    if (!snapshot.exists()) return null

    const data = snapshot.data()
    return {
      firstName: typeof data['firstName'] === 'string' ? data['firstName'] : '',
      lastName: typeof data['lastName'] === 'string' ? data['lastName'] : '',
      email: typeof data['email'] === 'string' ? data['email'] : '',
      phone: typeof data['phone'] === 'string' ? data['phone'] : '',
      dateOfBirthMs: millis(data['dateOfBirth'])
    }
  }

  observe(patientId: string, listener: (patient: Patient | null) => void): Unsubscribe {
    return onSnapshot(
      doc(firestore(), PATIENTS, patientId),
      (snapshot) => listener(snapshot.exists() ? toPatient(snapshot) : null),
      () => listener(null)
    )
  }
}

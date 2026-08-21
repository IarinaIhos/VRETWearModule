import type { PhoneCommand, PhoneCommandType } from '@domain/command'
import type {
  DevicePresence,
  Patient,
  PatientDraft,
  PatientIdentity,
  Therapist
} from '@domain/clinic'
import type { LiveSnapshot } from '@domain/live'
import type { VrCommand, VrCommandRequest, VrPresence } from '@domain/vr'
import type { PatientNote, SessionNote } from '@domain/note'
import type { Session, SessionReport } from '@domain/session'

/**
 * The ports: everything this application needs from the outside world, expressed as interfaces
 * it owns.
 *
 * Adapters in `infrastructure` implement these. Nothing above this file mentions Firebase, and
 * that is the whole point — the phone's domain layer stayed storage-agnostic and consequently
 * an entire database layer was added to it without touching the analysis pipeline. The same
 * discipline is what will let the video transport change from a direct peer connection to a
 * relayed one without the console noticing.
 *
 * Unsubscribe functions are returned rather than taking cancellation tokens, because every
 * subscription here is a real-time listener that leaks if forgotten.
 */
export type Unsubscribe = () => void

export interface AuthGateway {
  observeTherapist(listener: (therapist: Therapist | null) => void): Unsubscribe
  signIn(email: string, password: string): Promise<Therapist>
  signOut(): Promise<void>
}

/**
 * What came of creating a patient.
 *
 * The two documents cannot be written atomically — the rule guarding an identity asks the
 * database who owns the patient, and in a batched write that question is answered against the
 * state before the batch, where the patient does not exist yet. So the identity is written
 * second, and can fail on its own.
 *
 * Reported as a value rather than thrown, because the outcome is not a failure: the patient
 * exists and must appear in the caseload. Throwing would hide a created record behind an error,
 * and a clinician who believes nothing was saved adds the same patient twice.
 */
export interface PatientCreated {
  readonly patient: Patient
  /** Null when the identity was stored, or when the draft carried none to store. */
  readonly identityProblem: string | null
}

export interface PatientRepository {
  listForTherapist(therapistId: string): Promise<readonly Patient[]>
  /**
   * Creates the patient, and their identity record when one was given.
   *
   * Returns the stored patient rather than an id: the caller has a list on screen that must
   * include the new record immediately, and rebuilding it from the draft would mean the
   * presentation layer guessing at fields — status, timestamps — that the store decides.
   *
   * Throws only when the patient itself could not be written, which is the one case where
   * nothing was created.
   */
  create(draft: PatientDraft, therapistId: string): Promise<PatientCreated>
  observe(patientId: string, listener: (patient: Patient | null) => void): Unsubscribe
  /**
   * Reads the identifying record.
   *
   * A separate call on purpose: identity is never fetched alongside clinical data, so an
   * ordinary day's work — patient list, session history, live view — causes no personal data
   * to leave the database at all. Returns null when no identity document exists.
   */
  loadIdentity(patientId: string): Promise<PatientIdentity | null>
}

export interface SessionRepository {
  /**
   * Both ids are required, and `therapistId` is not redundant: Firestore rejects any query it
   * cannot prove will only return readable documents, so the query must constrain the same
   * field the security rule tests. Rules filter nothing — they accept or refuse the whole query.
   */
  listForPatient(patientId: string, therapistId: string): Promise<readonly Session[]>
  observe(sessionId: string, listener: (session: Session | null) => void): Unsubscribe
  /** Reads the chunked history and flattens it into one ordered series. */
  loadReport(sessionId: string): Promise<SessionReport>
  create(patientId: string, therapistId: string): Promise<string>
  /** Points the therapist's phone at a session, or at nothing when null. */
  setActiveSession(therapistId: string, sessionId: string | null): Promise<void>
  /**
   * Follows the binding as it changes.
   *
   * Read once at sign-in it goes stale the moment anything moves the phone — including this
   * console. Since the binding decides which session is being recorded, a stale copy of it is
   * the difference between watching the live session and watching an empty one.
   */
  observeActiveSession(
    therapistId: string,
    listener: (sessionId: string | null) => void
  ): Unsubscribe
}

export interface LiveChannel {
  observe(sessionId: string, listener: (snapshot: LiveSnapshot) => void): Unsubscribe
}

/**
 * The ownership mirror the Realtime Database rules authorise against.
 *
 * RTDB rules cannot read Firestore, so `sessionIndex/{sessionId}` is what says who a session
 * belongs to. Whoever creates a session must write it: the phone does so when it binds, but a
 * console that creates a session and immediately issues a command would otherwise have that
 * command denied for a session the rules have never heard of. Both write the same shape, so
 * whichever arrives first is correct and the second is a no-op.
 */
export interface SessionIndexWriter {
  register(sessionId: string, therapistId: string, patientId: string): Promise<void>
}

/**
 * One channel per consumer, on purpose. The phone and the headset have different vocabularies,
 * different failure modes and different panels reporting them; a shared channel would hand
 * every subscriber both devices' traffic and make each one filter out the other's. Whether the
 * two channels share a transport underneath is the adapters' business.
 */
export interface PhoneCommandChannel {
  issue(sessionId: string, type: PhoneCommandType, issuedBy: string): Promise<string>
  observe(
    sessionId: string,
    listener: (commands: readonly PhoneCommand[]) => void
  ): Unsubscribe
}

export interface VrCommandChannel {
  issue(sessionId: string, request: VrCommandRequest, issuedBy: string): Promise<string>
  observe(sessionId: string, listener: (commands: readonly VrCommand[]) => void): Unsubscribe
}

/**
 * The headset's side of the deployment: pointing it at a session and knowing it is alive.
 *
 * The device id is configured on the console once per headset — it is shown on the headset's
 * debug overlay while idle, and there is deliberately no way to enumerate devices from here
 * (the presence rules only allow reading a device you already know).
 */
export interface VrGateway {
  /**
   * Registers the session for the RTDB rules and points the headset at it. The headset
   * re-attaches within seconds of the link changing; no restart on the Unity side.
   */
  attach(vrDeviceId: string, sessionId: string, therapistId: string): Promise<void>
  observePresence(
    vrDeviceId: string,
    listener: (presence: VrPresence | null) => void
  ): Unsubscribe
  /**
   * Whether this console can currently reach the Realtime Database.
   *
   * The VR controls key off this rather than queueing offline: Unity refuses any command whose
   * `issuedAt` is over a minute old at receipt, so a press that cannot reach the server within
   * that minute is guaranteed to be skipped. Better a disabled button than a dead one.
   */
  observeConnected(listener: (connected: boolean) => void): Unsubscribe
}

/**
 * Notes are written the moment they are typed, never held until the session stops.
 *
 * A session that ends badly, or a console that closes, is exactly when the notes matter most
 * and exactly when unsaved ones would be lost. Firestore's offline queue covers a network drop,
 * so a note taken with no signal still lands.
 */
export interface NotesRepository {
  observePatientNotes(
    patientId: string,
    listener: (notes: readonly PatientNote[]) => void
  ): Unsubscribe
  addPatientNote(
    patientId: string,
    text: string,
    author: { readonly id: string; readonly name: string }
  ): Promise<void>

  observeSessionNotes(
    sessionId: string,
    listener: (notes: readonly SessionNote[]) => void
  ): Unsubscribe
  addSessionNote(
    sessionId: string,
    text: string,
    elapsedMs: number | null,
    author: { readonly id: string; readonly name: string }
  ): Promise<void>
}

export interface PresenceMonitor {
  observeForTherapist(
    therapistId: string,
    listener: (presence: DevicePresence | null) => void
  ): Unsubscribe
}

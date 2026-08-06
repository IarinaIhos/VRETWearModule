import type { Command, CommandType } from '@domain/command'
import type { DevicePresence, Patient, Therapist } from '@domain/clinic'
import type { LiveSnapshot } from '@domain/live'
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

export interface PatientRepository {
  listForTherapist(therapistId: string): Promise<readonly Patient[]>
  observe(patientId: string, listener: (patient: Patient | null) => void): Unsubscribe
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

export interface CommandChannel {
  issue(sessionId: string, type: CommandType, issuedBy: string): Promise<string>
  observe(sessionId: string, listener: (commands: readonly Command[]) => void): Unsubscribe
}

export interface PresenceMonitor {
  observeForTherapist(
    therapistId: string,
    listener: (presence: DevicePresence | null) => void
  ): Unsubscribe
}

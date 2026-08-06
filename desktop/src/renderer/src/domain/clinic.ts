/**
 * People and devices.
 *
 * Therapists are the only authenticated principals in the system. Patients are records, never
 * user accounts, and never sign in.
 */

export interface Therapist {
  /** The Firebase Auth uid. Also the document id, so rules compare it with no lookup. */
  readonly id: string
  readonly email: string
  readonly displayName: string
  readonly organisation: string
  readonly createdAtMs: number
  readonly lastSeenAtMs: number
  /** The session this therapist's phone is currently bound to; empty when unbound. */
  readonly activeSessionId: string
}

export interface PatientClinical {
  readonly phobiaType: string
  readonly diagnosisNotes: string
  readonly treatmentGoals: string
}

/**
 * A patient as the clinical views need them.
 *
 * Carries no identifying detail. Names, contact details and date of birth live in the
 * `identity` subcollection and are loaded only when a view genuinely needs them, so ordinary
 * work — patient lists, session history, the live view — never touches personal data at all.
 */
export interface Patient {
  readonly id: string
  readonly patientCode: string
  readonly status: 'active' | 'archived'
  readonly clinical: PatientClinical
  readonly createdAtMs: number
  readonly updatedAtMs: number
}

/**
 * Whether the relay phone is alive, and what it can see.
 *
 * `online` is set to false by Firebase's own servers when the phone drops, which is the only
 * way it can be trusted: a phone that loses power cannot report its own absence.
 */
export interface DevicePresence {
  readonly deviceId: string
  readonly therapistId: string
  readonly online: boolean
  readonly lastSeenAtMs: number
  readonly watchReachable: boolean
  readonly watchState: string
  readonly sensorError: string | null
}

/**
 * Whether the therapist may issue session commands right now, and if not, why.
 *
 * The desktop disables its controls rather than accepting commands into a void — with nobody
 * watching the phone, a command that silently goes nowhere is indistinguishable from one that
 * worked.
 */
export function commandAvailability(
  presence: DevicePresence | null
): { readonly allowed: boolean; readonly reason: string | null } {
  if (presence === null) return { allowed: false, reason: 'No relay phone has reported in.' }
  if (!presence.online) return { allowed: false, reason: 'The relay phone is offline.' }
  if (!presence.watchReachable) {
    return { allowed: false, reason: 'The phone cannot reach the watch.' }
  }
  /*
   * `sensorError` deliberately does not block.
   *
   * It describes what went wrong last time, not whether the relay can act now — "could not
   * find a stable pulse" is a reason to try again with the watch worn properly, and gating on
   * it would lock the therapist out of the very command that clears it. Only conditions that
   * genuinely make a command undeliverable disable the controls; everything else is shown and
   * left to the clinician's judgement.
   */
  return { allowed: true, reason: null }
}

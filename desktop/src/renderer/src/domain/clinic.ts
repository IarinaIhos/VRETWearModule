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
 * Who a patient actually is.
 *
 * Held in its own subcollection and never loaded by list or session views, so that access,
 * encryption and erasure can target it independently: under GDPR a patient may ask for their
 * personal data to be deleted while the clinical record is retained or anonymised, and with
 * this shape that is deleting one document rather than rewriting the record.
 *
 * Fetched only when a clinician explicitly asks for it — which is why it is loaded on demand
 * rather than arriving with the patient.
 */
export interface PatientIdentity {
  readonly firstName: string
  readonly lastName: string
  readonly email: string
  readonly phone: string
  readonly dateOfBirthMs: number
}

export function fullName(identity: PatientIdentity): string {
  const name = `${identity.firstName} ${identity.lastName}`.trim()
  return name === '' ? 'No name recorded' : name
}

/**
 * A patient about to exist.
 *
 * Separate from `Patient` because the two are genuinely different things: a draft has no id, no
 * timestamps and no status — those are the record's, not the clinician's, and inventing them
 * here would mean the form could disagree with what was stored.
 *
 * `identity` is nullable rather than blank-filled. A patient with no identifying detail is a
 * legitimate record — the whole point of holding identity separately is that clinical work does
 * not require it — and writing an empty identity document would put personal data storage in
 * place for someone who has none.
 */
export interface PatientDraft {
  readonly patientCode: string
  readonly clinical: PatientClinical
  readonly identity: PatientIdentity | null
}

/** Per-field so the form can mark the field that is wrong, rather than a banner that is not. */
export interface PatientDraftErrors {
  readonly patientCode?: string
  readonly firstName?: string
  readonly lastName?: string
  readonly email?: string
  readonly dateOfBirth?: string
}

/*
 * Codes are typed by clinicians and printed on paperwork, so spaces, dots, hyphens and
 * underscores are allowed and nothing else is: a code carrying a slash or a newline would break
 * the moment it reached a document path or a CSV export.
 */
const CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9 ._-]{0,23}$/
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/
const IMPLAUSIBLE_AGE_MS = 130 * 365.25 * 24 * 60 * 60 * 1000

/**
 * Checks a draft before it is written.
 *
 * `nowMs` is a parameter rather than a call to `Date.now()` so this stays a pure function of its
 * inputs — the same draft always produces the same verdict, which is what makes it testable
 * without freezing the clock.
 *
 * `takenCodes` are the codes already on screen. That makes this a check against the therapist's
 * own loaded caseload, not a uniqueness guarantee: two consoles adding a patient at the same
 * moment can still land on the same code, and only a database constraint could stop them. It
 * catches the mistake that actually happens — reusing a code the clinician can see.
 */
export function validatePatientDraft(
  draft: PatientDraft,
  takenCodes: readonly string[],
  nowMs: number
): PatientDraftErrors {
  const errors: Record<string, string> = {}

  const code = draft.patientCode.trim()
  if (code === '') {
    errors['patientCode'] = 'A patient code is required.'
  } else if (!CODE_PATTERN.test(code)) {
    errors['patientCode'] =
      'Letters, digits, spaces, dots, hyphens and underscores only, up to 24 characters.'
  } else if (takenCodes.some((taken) => taken.trim().toLowerCase() === code.toLowerCase())) {
    errors['patientCode'] = 'Another of your patients already uses that code.'
  }

  const identity = draft.identity
  if (identity !== null) {
    /*
     * Both names, or neither.
     *
     * A half-recorded identity is worse than none: it is personal data held on someone who
     * cannot be reliably identified from it, which is storage without the benefit. The caller
     * passes null when every identity field was left blank, so this only fires once the
     * clinician has started filling the section in.
     */
    if (identity.firstName.trim() === '') {
      errors['firstName'] = 'A first name is needed once any identifying detail is recorded.'
    }
    if (identity.lastName.trim() === '') {
      errors['lastName'] = 'A last name is needed once any identifying detail is recorded.'
    }
    if (identity.email.trim() !== '' && !EMAIL_PATTERN.test(identity.email.trim())) {
      errors['email'] = 'That does not look like an email address.'
    }
    // Zero means "not recorded" throughout this codebase, so it is not a date to check.
    if (identity.dateOfBirthMs !== 0) {
      if (identity.dateOfBirthMs > nowMs) {
        errors['dateOfBirth'] = 'A date of birth cannot be in the future.'
      } else if (nowMs - identity.dateOfBirthMs > IMPLAUSIBLE_AGE_MS) {
        errors['dateOfBirth'] = 'That date of birth is not plausible.'
      }
    }
  }

  return errors
}

export function hasProblems(errors: PatientDraftErrors): boolean {
  return Object.keys(errors).length > 0
}

/**
 * The next code in the `PT-0000` series, as a starting point the clinician can overwrite.
 *
 * Derived from the caseload already loaded, which makes it a convenience rather than an
 * allocator — it cannot see codes belonging to other therapists, and does not need to, since
 * codes only have to be distinguishable within the list they appear in.
 */
export function suggestPatientCode(existing: readonly Patient[]): string {
  let highest = 0
  for (const patient of existing) {
    const match = /^PT-(\d{1,6})$/i.exec(patient.patientCode.trim())
    if (match !== null) highest = Math.max(highest, Number(match[1]))
  }
  return `PT-${String(highest + 1).padStart(4, '0')}`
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
export interface CommandAvailability {
  readonly allowed: boolean
  /** Shown whether or not commands are blocked — an unknown relay is still worth reporting. */
  readonly reason: string | null
}

export function commandAvailability(presence: DevicePresence | null): CommandAvailability {
  /*
   * An unknown relay does not block.
   *
   * Null means the console cannot find a presence node — usually because no phone has recorded
   * its device id yet — which is not the same as knowing the phone is dead. Failing closed on
   * "I don't know" would lock a therapist out of the instrument over a missing pointer, and the
   * command protocol already answers the question properly: a command that is never
   * acknowledged reports the phone as unresponsive. Presence is an early warning, not the
   * authority.
   */
  if (presence === null) {
    return {
      allowed: true,
      reason: 'No relay phone has reported in. Commands will be sent, but may not be answered.'
    }
  }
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

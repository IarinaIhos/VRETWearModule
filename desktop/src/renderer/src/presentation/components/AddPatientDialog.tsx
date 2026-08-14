import { useState, type FormEvent } from 'react'

import {
  hasProblems,
  validatePatientDraft,
  type PatientDraft,
  type PatientDraftErrors
} from '@domain/clinic'

import { Modal } from './Modal'

/**
 * Creating a patient record.
 *
 * The form is in two halves because the data is: a clinical record, which this system needs, and
 * an identity, which it mostly does not. The identity half is explicitly optional and says why —
 * a therapist who skips it has a fully working patient, and one fewer person's personal data
 * stored for the privilege.
 *
 * Held as strings, not as a `PatientDraft`. A half-typed date is not a date, and a draft built
 * from every keystroke would have to represent that; keeping the raw text and converting once,
 * on submit, keeps the domain type meaning what it says.
 */
export function AddPatientDialog({
  suggestedCode,
  takenCodes,
  onCancel,
  onCreate
}: {
  readonly suggestedCode: string
  readonly takenCodes: readonly string[]
  readonly onCancel: () => void
  /**
   * Resolves false only when nothing was created, which is the only case this dialog stays open
   * for. Anything worth saying about a patient that *was* created belongs on the list behind it,
   * where it can still be read once this is gone.
   */
  readonly onCreate: (draft: PatientDraft) => Promise<{ readonly ok: boolean; readonly message?: string }>
}): JSX.Element {
  const [patientCode, setPatientCode] = useState(suggestedCode)
  const [phobiaType, setPhobiaType] = useState('')
  const [treatmentGoals, setTreatmentGoals] = useState('')
  const [diagnosisNotes, setDiagnosisNotes] = useState('')

  const [firstName, setFirstName] = useState('')
  const [lastName, setLastName] = useState('')
  const [email, setEmail] = useState('')
  const [phone, setPhone] = useState('')
  const [dateOfBirth, setDateOfBirth] = useState('')

  const [errors, setErrors] = useState<PatientDraftErrors>({})
  const [failure, setFailure] = useState<string | null>(null)
  const [isSaving, setIsSaving] = useState(false)

  /*
   * An identity is recorded only if something was actually typed into that half of the form.
   *
   * Blank fields are not an identity with empty values — they are the clinician declining to
   * record one, and the two must not produce the same write.
   */
  const identityFields = [firstName, lastName, email, phone, dateOfBirth]
  const wantsIdentity = identityFields.some((field) => field.trim() !== '')

  const buildDraft = (): PatientDraft => ({
    patientCode,
    clinical: { phobiaType, diagnosisNotes, treatmentGoals },
    identity: wantsIdentity
      ? {
          firstName,
          lastName,
          email,
          phone,
          // Parsed as local midday, not midnight. A date taken at midnight and shifted by a
          // timezone offset lands on the previous day, which for a date of birth is simply wrong.
          dateOfBirthMs: dateOfBirth === '' ? 0 : Date.parse(`${dateOfBirth}T12:00:00`)
        }
      : null
  })

  const submit = (event: FormEvent): void => {
    event.preventDefault()
    if (isSaving) return

    const draft = buildDraft()
    const problems = validatePatientDraft(draft, takenCodes, Date.now())
    setErrors(problems)
    setFailure(null)
    if (hasProblems(problems)) return

    setIsSaving(true)
    void onCreate(draft)
      .then((outcome) => {
        // The dialog stays open on failure. Closing it would discard everything typed at the
        // exact moment the clinician needs to try again.
        if (!outcome.ok) setFailure(outcome.message ?? 'The patient could not be saved.')
      })
      .finally(() => setIsSaving(false))
  }

  return (
    <Modal
      title="Add a patient"
      description="A patient code identifies the record. Everything else can be filled in later."
      onClose={onCancel}
      labelledBy="add-patient-title"
    >
      <form onSubmit={submit}>
        <div className="modal-body">
          <div className="stack">
            <Field
              label="Patient code"
              hint="Shown throughout the console in place of a name."
              error={errors.patientCode}
            >
              <input
                value={patientCode}
                autoFocus
                spellCheck={false}
                placeholder="PT-0001"
                onChange={(event) => setPatientCode(event.target.value)}
                disabled={isSaving}
                aria-invalid={errors.patientCode !== undefined}
              />
            </Field>

            <Field label="Phobia type">
              <input
                value={phobiaType}
                placeholder="Acrophobia"
                onChange={(event) => setPhobiaType(event.target.value)}
                disabled={isSaving}
              />
            </Field>

            <Field label="Treatment goal">
              <input
                value={treatmentGoals}
                placeholder="Tolerate a glass balcony at 20 m"
                onChange={(event) => setTreatmentGoals(event.target.value)}
                disabled={isSaving}
              />
            </Field>

            <Field label="Standing notes">
              <textarea
                value={diagnosisNotes}
                rows={3}
                placeholder="Context that applies to every session."
                onChange={(event) => setDiagnosisNotes(event.target.value)}
                disabled={isSaving}
              />
            </Field>
          </div>

          <section className="modal-section">
            <div className="card-head" style={{ marginBottom: 4 }}>
              <h3>Identity</h3>
              <span className="tiny muted">optional</span>
            </div>
            <p className="tiny muted" style={{ marginBottom: 12 }}>
              Stored apart from the clinical record and never loaded by list, session or live
              views. Leave it empty and none is created.
            </p>

            <div className="pair">
              <Field label="First name" error={errors.firstName}>
                <input
                  value={firstName}
                  autoComplete="off"
                  onChange={(event) => setFirstName(event.target.value)}
                  disabled={isSaving}
                  aria-invalid={errors.firstName !== undefined}
                />
              </Field>
              <Field label="Last name" error={errors.lastName}>
                <input
                  value={lastName}
                  autoComplete="off"
                  onChange={(event) => setLastName(event.target.value)}
                  disabled={isSaving}
                  aria-invalid={errors.lastName !== undefined}
                />
              </Field>
              <Field label="Email" error={errors.email}>
                <input
                  type="email"
                  value={email}
                  autoComplete="off"
                  onChange={(event) => setEmail(event.target.value)}
                  disabled={isSaving}
                  aria-invalid={errors.email !== undefined}
                />
              </Field>
              <Field label="Phone">
                <input
                  type="tel"
                  value={phone}
                  autoComplete="off"
                  onChange={(event) => setPhone(event.target.value)}
                  disabled={isSaving}
                />
              </Field>
              <Field label="Date of birth" error={errors.dateOfBirth}>
                <input
                  type="date"
                  value={dateOfBirth}
                  onChange={(event) => setDateOfBirth(event.target.value)}
                  disabled={isSaving}
                  aria-invalid={errors.dateOfBirth !== undefined}
                />
              </Field>
            </div>
          </section>

          {failure !== null && (
            <div className="banner crit">
              <div>
                <strong>Nothing was saved.</strong>
                {failure}
              </div>
            </div>
          )}
        </div>

        <div className="modal-foot">
          <button type="button" className="btn quiet" onClick={onCancel} disabled={isSaving}>
            Cancel
          </button>
          <button type="submit" className="btn" disabled={isSaving}>
            {isSaving ? 'Adding…' : 'Add patient'}
          </button>
        </div>
      </form>
    </Modal>
  )
}

/**
 * A labelled control with its own error.
 *
 * The message sits under the field it belongs to rather than in a summary at the top, so
 * "a first name is needed" is read beside the empty box and not several fields away from it.
 */
function Field({
  label,
  hint,
  error,
  children
}: {
  readonly label: string
  // Explicitly `| undefined`: under `exactOptionalPropertyTypes` an optional property refuses a
  // value that is present and undefined, which is exactly what reading an absent error yields.
  readonly hint?: string | undefined
  readonly error?: string | undefined
  readonly children: JSX.Element
}): JSX.Element {
  return (
    <label className="field">
      <span>{label}</span>
      {children}
      {error !== undefined ? (
        <span className="field-error" role="alert">
          {error}
        </span>
      ) : (
        hint !== undefined && <span className="field-hint">{hint}</span>
      )}
    </label>
  )
}

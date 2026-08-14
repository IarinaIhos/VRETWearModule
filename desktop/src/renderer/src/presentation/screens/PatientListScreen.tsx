import { useEffect, useMemo, useState } from 'react'

import { suggestPatientCode } from '@domain/clinic'
import { isLocked } from '@domain/controls'

import { AddPatientDialog } from '../components/AddPatientDialog'
import { formatDate } from '../format'
import { useAuthStore } from '../state/authStore'
import { useClinicStore } from '../state/clinicStore'

/**
 * The therapist's caseload.
 *
 * Patient codes and clinical context only — never names. Identifying data lives in the
 * `identity` subcollection and is not loaded by a list view, so a therapist working through
 * their day never causes personal data to leave the database.
 */
export function PatientListScreen(): JSX.Element {
  const therapist = useAuthStore((state) => state.therapist)
  const patients = useClinicStore((state) => state.patients)
  const isLoading = useClinicStore((state) => state.isLoading)
  const error = useClinicStore((state) => state.error)
  const loadPatients = useClinicStore((state) => state.loadPatients)
  const openPatient = useClinicStore((state) => state.openPatient)
  const addPatient = useClinicStore((state) => state.addPatient)
  const activeSessionPatientId = useClinicStore((state) => state.activeSessionPatientId)
  const activeStage = useClinicStore((state) => state.activeStage)

  const [isAdding, setIsAdding] = useState(false)
  // Outlives the dialog on purpose: it reports something about a patient that was created, and
  // the dialog is gone by the time there is anything to report.
  const [notice, setNotice] = useState<string | null>(null)

  const therapistId = therapist?.id

  useEffect(() => {
    if (therapistId !== undefined) void loadPatients(therapistId)
  }, [therapistId, loadPatients])

  const active = patients.filter((p) => p.status === 'active').length
  const archived = patients.length - active

  // Both derived from the caseload, and both only consulted when the dialog opens — recomputing
  // them per render would be work done for a dialog that is usually not on screen.
  const suggestedCode = useMemo(() => suggestPatientCode(patients), [patients])
  const takenCodes = useMemo(() => patients.map((p) => p.patientCode), [patients])

  return (
    <section className="stack">
      <div className="card-head">
        <div>
          <h2>Your patients</h2>
          <span className="tiny muted">
            {active} active{archived > 0 ? ` · ${archived} archived` : ''}
          </span>
        </div>
        {/* Disabled while the caseload is still arriving: the suggested code and the duplicate
            check are both read from a list that is not yet complete. */}
        <button
          type="button"
          className="btn"
          onClick={() => setIsAdding(true)}
          disabled={therapistId === undefined || isLoading}
        >
          Add patient
        </button>
      </div>

      {error !== null && (
        <div className="banner crit">
          <div>
            <strong>{error}</strong>
          </div>
        </div>
      )}

      {/* Dismissable rather than timed: it describes a record that is now incomplete, which is
          not something to make a clinician read quickly. */}
      {notice !== null && (
        <div className="banner warn">
          <div>{notice}</div>
          <span className="grow" />
          <button type="button" className="linkbtn" onClick={() => setNotice(null)}>
            Dismiss
          </button>
        </div>
      )}
      {isLoading && <p className="muted tiny">Loading…</p>}
      {!isLoading && error === null && patients.length === 0 && (
        <p className="muted tiny">
          No patients are assigned to you. Add one to start recording sessions.
        </p>
      )}

      <ul className="rows">
        {patients.map((patient) => (
          <li key={patient.id}>
            <button
              type="button"
              className="row"
              onClick={() =>
                therapistId !== undefined && void openPatient(patient, therapistId)
              }
            >
              <span className="code">{patient.patientCode}</span>
              <span className="tiny muted">
                {patient.clinical.phobiaType || 'No phobia type recorded'}
              </span>
              <span className="grow" />
              {activeSessionPatientId === patient.id && isLocked(activeStage) && (
                <span className="pill warn">
                  <span className="dot" />
                  Session running
                </span>
              )}
              {patient.status !== 'active' && <span className="pill">archived</span>}
              <span className="tiny faint">Updated {formatDate(patient.updatedAtMs)}</span>
            </button>
          </li>
        ))}
      </ul>

      {isAdding && therapistId !== undefined && (
        <AddPatientDialog
          suggestedCode={suggestedCode}
          takenCodes={takenCodes}
          onCancel={() => setIsAdding(false)}
          onCreate={async (draft) => {
            const outcome = await addPatient(draft, therapistId)
            // Closed here rather than by the dialog, so the list owns whether the dialog is on
            // screen and there is no moment where both believe they are in charge of it.
            if (outcome.ok) {
              setNotice(outcome.warning)
              setIsAdding(false)
              return { ok: true }
            }
            return { ok: false, message: outcome.message }
          }}
        />
      )}
    </section>
  )
}

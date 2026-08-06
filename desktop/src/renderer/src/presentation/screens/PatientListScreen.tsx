import { useEffect } from 'react'

import { formatDateTime } from '../format'
import { useAuthStore } from '../state/authStore'
import { useClinicStore } from '../state/clinicStore'

/**
 * The therapist's caseload.
 *
 * Shows patient codes and clinical context, never names — identifying data lives in the
 * `identity` subcollection and is not loaded by ordinary views. A therapist working through
 * their day never causes personal data to leave the database at all.
 */
export function PatientListScreen(): JSX.Element {
  const therapist = useAuthStore((state) => state.therapist)
  const patients = useClinicStore((state) => state.patients)
  const isLoading = useClinicStore((state) => state.isLoading)
  const error = useClinicStore((state) => state.error)
  const loadPatients = useClinicStore((state) => state.loadPatients)
  const openPatient = useClinicStore((state) => state.openPatient)

  const therapistId = therapist?.id

  useEffect(() => {
    if (therapistId !== undefined) void loadPatients(therapistId)
  }, [therapistId, loadPatients])

  return (
    <section className="panel">
      <header className="panel-head">
        <h2>Patients</h2>
        <span className="muted">{patients.length} in your caseload</span>
      </header>

      {error !== null && <p className="error">{error}</p>}
      {isLoading && <p className="muted">Loading…</p>}
      {!isLoading && error === null && patients.length === 0 && (
        <p className="muted">No patients are assigned to you.</p>
      )}

      <ul className="rows">
        {patients.map((patient) => (
          <li key={patient.id}>
            <button
              type="button"
              className="row"
              onClick={() => therapistId !== undefined && void openPatient(patient, therapistId)}
            >
              <span className="row-main">
                <strong>{patient.patientCode}</strong>
                <span className="muted">
                  {patient.clinical.phobiaType || 'No phobia type recorded'}
                </span>
              </span>
              <span className="row-side">
                <span className={patient.status === 'active' ? 'tag tag-active' : 'tag'}>
                  {patient.status}
                </span>
                <span className="muted small">
                  Updated {formatDateTime(patient.updatedAtMs)}
                </span>
              </span>
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

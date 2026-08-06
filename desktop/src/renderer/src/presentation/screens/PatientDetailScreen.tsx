import { formatDateTime, formatDuration } from '../format'
import { useClinicStore } from '../state/clinicStore'

/**
 * One patient's clinical context and session history.
 *
 * Sessions come back most-recent-first from the `patientId + startedAt` index. A session that
 * was created but never started sorts with no start time, which is why the list falls back to
 * the creation time rather than showing a blank.
 */
export function PatientDetailScreen(): JSX.Element {
  const patient = useClinicStore((state) => state.selectedPatient)
  const sessions = useClinicStore((state) => state.sessions)
  const isLoading = useClinicStore((state) => state.isLoading)
  const error = useClinicStore((state) => state.error)
  const openSession = useClinicStore((state) => state.openSession)
  const back = useClinicStore((state) => state.back)

  if (patient === null) return <p className="muted">No patient selected.</p>

  return (
    <section className="panel">
      <header className="panel-head">
        <div>
          <button type="button" className="link" onClick={back}>
            ← Patients
          </button>
          <h2>{patient.patientCode}</h2>
        </div>
        <span className={patient.status === 'active' ? 'tag tag-active' : 'tag'}>
          {patient.status}
        </span>
      </header>

      <dl className="facts">
        <dt>Phobia type</dt>
        <dd>{patient.clinical.phobiaType || '—'}</dd>
        <dt>Treatment goals</dt>
        <dd>{patient.clinical.treatmentGoals || '—'}</dd>
        <dt>Notes</dt>
        <dd>{patient.clinical.diagnosisNotes || '—'}</dd>
      </dl>

      <h3>Sessions</h3>
      {error !== null && <p className="error">{error}</p>}
      {isLoading && <p className="muted">Loading…</p>}
      {!isLoading && sessions.length === 0 && (
        <p className="muted">No sessions recorded for this patient yet.</p>
      )}

      <ul className="rows">
        {sessions.map((session) => (
          <li key={session.id}>
            <button
              type="button"
              className="row"
              onClick={() => void openSession(session.id)}
            >
              <span className="row-main">
                <strong>{formatDateTime(session.startedAtMs ?? session.createdAtMs)}</strong>
                <span className="muted">
                  {session.summary === null
                    ? 'No summary — session did not complete'
                    : `${formatDuration(session.summary.durationMs)} · ` +
                      `${session.summary.sampleCount} readings`}
                </span>
              </span>
              <span className="row-side">
                <span className={`tag tag-${session.status}`}>{session.status}</span>
              </span>
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

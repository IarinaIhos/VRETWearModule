import { useEffect, useState } from 'react'

import { fullName, type PatientIdentity } from '@domain/clinic'
import { newestFirst } from '@domain/note'

import { deps } from '../../composition'

import { NoteComposer } from '../components/NoteComposer'
import { formatDate, formatDateTime, formatDuration, formatPercent } from '../format'
import { useAuthStore } from '../state/authStore'
import { useClinicStore } from '../state/clinicStore'
import { useNotesStore } from '../state/notesStore'

/**
 * One patient: their standing clinical picture, their notes, and their session history.
 *
 * Sessions come back most-recent-first and carry their own verdict — duration, reading count,
 * coverage and worst alert level — so a therapist can choose which one to open without opening
 * three.
 */
export function PatientDetailScreen(): JSX.Element {
  const patient = useClinicStore((state) => state.selectedPatient)
  const sessions = useClinicStore((state) => state.sessions)
  const isLoading = useClinicStore((state) => state.isLoading)
  const error = useClinicStore((state) => state.error)
  const openSession = useClinicStore((state) => state.openSession)
  const openLive = useClinicStore((state) => state.openLive)
  const startSession = useClinicStore((state) => state.startSession)
  const activeSessionId = useClinicStore((state) => state.activeSessionId)
  const activeSessionPatientId = useClinicStore((state) => state.activeSessionPatientId)
  const activeStage = useClinicStore((state) => state.activeStage)

  const therapist = useAuthStore((state) => state.therapist)
  const patientNotes = useNotesStore((state) => state.patientNotes)
  const watchPatient = useNotesStore((state) => state.watchPatient)
  const addPatientNote = useNotesStore((state) => state.addPatientNote)

  const patientId = patient?.id
  useEffect(() => {
    if (patientId !== undefined) watchPatient(patientId)
  }, [patientId, watchPatient])

  if (patient === null || therapist === null) {
    return <p className="muted tiny">No patient selected.</p>
  }

  // A binding that has finished is history, not a session to return to — offering "open" for it
  // would send a therapist to a screen with nothing running.
  const thisPatientIsLive =
    activeSessionId !== '' &&
    activeSessionPatientId === patient.id &&
    activeStage !== 'finished'
  // Only warned about when the owning patient is actually known — an unknown owner is not
  // evidence of a conflict, and guessing would put a false claim in front of a clinician.
  const anotherPatientIsLive =
    activeSessionId !== '' &&
    activeSessionPatientId !== '' &&
    activeSessionPatientId !== patient.id &&
    activeStage !== 'finished'

  const author = { id: therapist.id, name: therapist.displayName || therapist.email }

  return (
    <section className="stack">
      <div className="card-head">
        <div>
          <h2>{patient.patientCode}</h2>
          <span className="tiny muted">
            {patient.clinical.phobiaType || 'No phobia type recorded'} · added{' '}
            {formatDate(patient.createdAtMs)}
          </span>
        </div>
        <div className="cluster">
          {patient.status !== 'active' && <span className="pill">archived</span>}
          {thisPatientIsLive ? (
            <button type="button" className="btn go" onClick={() => openLive(activeSessionId)}>
              {activeStage === 'explain' ? 'Continue setup' : 'Return to session'}
            </button>
          ) : (
            <button
              type="button"
              className="btn go"
              disabled={isLoading || patient.status !== 'active'}
              onClick={() => void startSession(patient, therapist.id)}
            >
              Start new session
            </button>
          )}
        </div>
      </div>

      {anotherPatientIsLive && (
        <div className="banner warn">
          <div>
            <strong>Another patient&rsquo;s session is running.</strong>
            Starting one here stops that session first — the watch runs one session at a time, so
            it has to be released before {patient.patientCode} can use it. The stopped session
            keeps everything it recorded and its report.
          </div>
        </div>
      )}

      <div className="split">
        <div className="stack">
          <div className="card sunk">
            <div className="card-head" style={{ marginBottom: 8 }}>
              <h3>Clinical</h3>
              <button type="button" className="linkbtn">
                Edit
              </button>
            </div>
            <Fact label="Phobia type" value={patient.clinical.phobiaType} />
            <Fact label="Treatment goal" value={patient.clinical.treatmentGoals} />
            <Fact label="Standing notes" value={patient.clinical.diagnosisNotes} last />
          </div>

          <div className="card sunk">
            <div className="card-head" style={{ marginBottom: 8 }}>
              <h3>Patient notes</h3>
              <span className="tiny muted">
                {patientNotes.length === 0
                  ? 'none yet'
                  : `${patientNotes.length} ${patientNotes.length === 1 ? 'entry' : 'entries'}`}
              </span>
            </div>

            <NoteComposer
              placeholder={`Add a note about ${patient.patientCode}…`}
              submitLabel="Save"
              onSubmit={(text) => addPatientNote(patient.id, text, author)}
            />

            <div style={{ marginTop: 6 }}>
              {newestFirst(patientNotes).map((note) => (
                <div className="note" key={note.id}>
                  <span className="when">{formatDate(note.writtenAtMs)}</span>
                  <span>
                    <span className="what">{note.text}</span>
                    <span className="who">{note.authorName}</span>
                  </span>
                </div>
              ))}
            </div>
          </div>

          <IdentityCard patientId={patient.id} />
        </div>

        <div className="card">
          <div className="card-head">
            <h3>Session history</h3>
            <span className="tiny muted">
              {sessions.length} recorded
            </span>
          </div>

          {error !== null && (
            <div className="banner crit" style={{ marginBottom: 10 }}>
              <div>
                <strong>{error}</strong>
              </div>
            </div>
          )}
          {isLoading && <p className="muted tiny">Loading…</p>}
          {!isLoading && sessions.length === 0 && (
            <p className="muted tiny">
              No completed sessions yet. A session appears here once it has started.
            </p>
          )}

          <ul className="rows">
            {sessions.map((session) => {
              const summary = session.summary
              const peak = summary?.peakAlertLevel ?? 'NONE'
              return (
                <li key={session.id}>
                  <button
                    type="button"
                    className="row block"
                    onClick={() => void openSession(session.id)}
                  >
                    <span style={{ flex: 1 }}>
                      <span style={{ fontWeight: 700, display: 'block' }}>
                        {formatDateTime(session.startedAtMs ?? session.createdAtMs)}
                      </span>
                      <span className="tiny muted">
                        {summary === null
                          ? 'No summary — the session did not complete'
                          : `${formatDuration(summary.durationMs)} · ${summary.sampleCount} readings · coverage ${formatPercent(summary.dataCoverage)}`}
                      </span>
                    </span>
                    {peak === 'HIGH' && <span className="pill crit">high alert</span>}
                    {peak === 'ELEVATED' && <span className="pill warn">elevated</span>}
                    <span className="pill">{session.status}</span>
                  </button>
                </li>
              )
            })}
          </ul>
        </div>
      </div>
    </section>
  )
}

/**
 * Who the patient is, on request.
 *
 * Loaded only when asked for and dismissable again, so identifying data is on screen for as
 * long as a clinician needs it and no longer. Nothing here is cached between patients — leaving
 * one record and opening another must not carry a name with it.
 */
function IdentityCard({ patientId }: { readonly patientId: string }): JSX.Element {
  const [identity, setIdentity] = useState<PatientIdentity | null>(null)
  const [state, setState] = useState<'hidden' | 'loading' | 'shown' | 'missing'>('hidden')
  const [error, setError] = useState<string | null>(null)

  // Re-hidden whenever the patient changes.
  useEffect(() => {
    setIdentity(null)
    setState('hidden')
    setError(null)
  }, [patientId])

  const reveal = (): void => {
    setState('loading')
    setError(null)
    void deps()
      .patients.loadIdentity(patientId)
      .then((loaded) => {
        if (loaded === null) {
          setState('missing')
          return
        }
        setIdentity(loaded)
        setState('shown')
      })
      .catch((cause: unknown) => {
        setState('hidden')
        setError(cause instanceof Error ? cause.message : 'Could not load the identity record.')
      })
  }

  return (
    <div className="card sunk">
      <div className="card-head" style={{ marginBottom: 6 }}>
        <h3>Identity</h3>
        {state === 'shown' && (
          <button
            type="button"
            className="linkbtn"
            onClick={() => {
              setIdentity(null)
              setState('hidden')
            }}
          >
            Hide
          </button>
        )}
      </div>

      {state !== 'shown' && (
        <p className="tiny muted" style={{ marginBottom: 10 }}>
          Held separately and never loaded with clinical views.
        </p>
      )}

      {error !== null && (
        <p className="tiny" style={{ color: 'var(--red)', marginBottom: 8 }}>
          {error}
        </p>
      )}

      {state === 'missing' && (
        <p className="tiny muted" style={{ marginBottom: 10 }}>
          No identity record exists for this patient.
        </p>
      )}

      {state === 'shown' && identity !== null ? (
        <>
          <Fact label="Name" value={fullName(identity)} />
          <Fact label="Date of birth" value={formatDate(identity.dateOfBirthMs)} />
          <Fact label="Email" value={identity.email} />
          <Fact label="Phone" value={identity.phone} last />
        </>
      ) : (
        <button
          type="button"
          className="btn quiet sm"
          disabled={state === 'loading'}
          onClick={reveal}
        >
          {state === 'loading' ? 'Loading…' : 'Reveal identity'}
        </button>
      )}
    </div>
  )
}

function Fact({
  label,
  value,
  last = false
}: {
  readonly label: string
  readonly value: string
  readonly last?: boolean
}): JSX.Element {
  return (
    <div style={{ marginBottom: last ? 0 : 9 }}>
      <div className="tiny muted">{label}</div>
      <div className="tiny">{value || '—'}</div>
    </div>
  )
}

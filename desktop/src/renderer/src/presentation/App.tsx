import { useEffect } from 'react'

import { useAuthStore } from './state/authStore'
import { useClinicStore } from './state/clinicStore'
import { LiveSessionScreen } from './screens/LiveSessionScreen'
import { PatientDetailScreen } from './screens/PatientDetailScreen'
import { PatientListScreen } from './screens/PatientListScreen'
import { SessionDetailScreen } from './screens/SessionDetailScreen'
import { SignInScreen } from './screens/SignInScreen'

export function App(): JSX.Element {
  const start = useAuthStore((state) => state.start)
  const status = useAuthStore((state) => state.status)
  const therapist = useAuthStore((state) => state.therapist)
  const signOut = useAuthStore((state) => state.signOut)
  const view = useClinicStore((state) => state.view)
  const openLive = useClinicStore((state) => state.openLive)
  const back = useClinicStore((state) => state.back)
  const activeSessionId = useClinicStore((state) => state.activeSessionId)
  const watchBinding = useClinicStore((state) => state.watchBinding)

  useEffect(() => start(), [start])

  // Followed live rather than snapshotted: anything can move the phone — this console, another
  // console, or the phone rebinding after a restart — and a stale binding means watching the
  // wrong session.
  const therapistId = therapist?.id
  useEffect(() => {
    if (therapistId !== undefined) watchBinding(therapistId)
  }, [therapistId, watchBinding])

  if (status === 'restoring') {
    return (
      <main className="centered">
        <p className="muted">Restoring session…</p>
      </main>
    )
  }

  if (status === 'signedOut' || therapist === null) {
    return <SignInScreen />
  }

  return (
    <div className="shell">
      <header className="topbar">
        <span className="brand">VRET</span>
        <nav className="nav">
          <button
            type="button"
            className={view.name === 'live' ? 'navlink' : 'navlink navlink-on'}
            onClick={back}
          >
            Patients
          </button>
          {/* Only offered when a session actually exists to rejoin. A "Live" tab that leads
              nowhere invites the therapist to look for data that was never being recorded. */}
          {activeSessionId !== '' && (
            <button
              type="button"
              className={view.name === 'live' ? 'navlink navlink-on' : 'navlink'}
              onClick={() => openLive(activeSessionId)}
            >
              Live
            </button>
          )}
        </nav>
        <span className="spacer" />
        <span className="muted">{therapist.displayName || therapist.email}</span>
        {/* The bound session is shown persistently: it is the single field that decides which
            session the unattended phone is recording, so it should never be a surprise. */}
        <span className="muted small mono">
          {activeSessionId === '' ? 'no active session' : `bound: ${activeSessionId}`}
        </span>
        <button type="button" className="ghost" onClick={() => void signOut()}>
          Sign out
        </button>
      </header>

      <main className="content">
        {view.name === 'patients' && <PatientListScreen />}
        {view.name === 'patient' && <PatientDetailScreen />}
        {view.name === 'session' && <SessionDetailScreen />}
        {view.name === 'live' && <LiveSessionScreen sessionId={view.sessionId} />}
      </main>
    </div>
  )
}

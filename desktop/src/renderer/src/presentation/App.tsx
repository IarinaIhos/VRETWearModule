import { useEffect } from 'react'

import { useAuthStore } from './state/authStore'
import { useClinicStore } from './state/clinicStore'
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

  useEffect(() => start(), [start])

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
        <span className="spacer" />
        <span className="muted">{therapist.displayName || therapist.email}</span>
        {/* The bound session is shown persistently: it is the single field that decides which
            session the unattended phone is recording, so it should never be a surprise. */}
        <span className="muted small mono">
          {therapist.activeSessionId === ''
            ? 'no active session'
            : `bound: ${therapist.activeSessionId}`}
        </span>
        <button type="button" className="ghost" onClick={() => void signOut()}>
          Sign out
        </button>
      </header>

      <main className="content">
        {view.name === 'patients' && <PatientListScreen />}
        {view.name === 'patient' && <PatientDetailScreen />}
        {view.name === 'session' && <SessionDetailScreen />}
      </main>
    </div>
  )
}

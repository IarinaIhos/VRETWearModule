import { useEffect, useState } from 'react'

import { isLocked } from '@domain/controls'

import { DeviceStatus } from './components/DeviceStatus'
import { BackIcon, HomeIcon } from './components/Icons'
import { Modal } from './components/Modal'
import { LiveSessionScreen } from './screens/LiveSessionScreen'
import { PatientDetailScreen } from './screens/PatientDetailScreen'
import { PatientListScreen } from './screens/PatientListScreen'
import { SessionDetailScreen } from './screens/SessionDetailScreen'
import { SignInScreen } from './screens/SignInScreen'
import { useAuthStore } from './state/authStore'
import { useClinicStore } from './state/clinicStore'
import { useLiveStore } from './state/liveStore'

export function App(): JSX.Element {
  const start = useAuthStore((state) => state.start)
  const status = useAuthStore((state) => state.status)
  const therapist = useAuthStore((state) => state.therapist)
  const signOut = useAuthStore((state) => state.signOut)

  const view = useClinicStore((state) => state.view)
  const openLive = useClinicStore((state) => state.openLive)
  const back = useClinicStore((state) => state.back)
  const home = useClinicStore((state) => state.home)
  const activeSessionId = useClinicStore((state) => state.activeSessionId)
  const activeStage = useClinicStore((state) => state.activeStage)
  const watchBinding = useClinicStore((state) => state.watchBinding)
  const selected = useClinicStore((state) => state.selectedPatient)
  const presence = useLiveStore((state) => state.presence)
  const watchPresence = useLiveStore((state) => state.watchPresence)

  const [isConfirmingSignOut, setIsConfirmingSignOut] = useState(false)

  useEffect(() => start(), [start])

  // Followed live rather than snapshotted: anything can move the phone — this console, another
  // console, or the phone rebinding after a restart — and a stale binding means watching the
  // wrong session.
  const therapistId = therapist?.id
  useEffect(() => {
    if (therapistId === undefined) return
    watchBinding(therapistId)
    watchPresence(therapistId)
  }, [therapistId, watchBinding, watchPresence])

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

  const navLocked = view.name === 'live' && isLocked(activeStage)

  // Named by what is on screen, not by the route: "Patient · PT-0001" tells a therapist which
  // record they are looking at without reading further down the page.
  const title =
    view.name === 'patients'
      ? 'Patients'
      : view.name === 'patient'
        ? `Patient · ${selected?.patientCode ?? ''}`
        : view.name === 'live'
          ? `Live · ${selected?.patientCode ?? 'session'}`
          : `Report · ${selected?.patientCode ?? ''}`

  const initials = (therapist.displayName || therapist.email)
    .split(/[\s@.]+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((part) => part[0]?.toUpperCase() ?? '')
    .join('')

  return (
    <div className="shell">
      <header className="topbar">
        {/* Locked once a session is under way: the therapist is operating an instrument, not
            browsing records, and the way out is to stop the session deliberately. */}
        <button
          type="button"
          className="iconbtn"
          onClick={back}
          disabled={view.name === 'patients' || navLocked}
          aria-label="Back"
          title={navLocked ? 'Stop the session to leave' : 'Back'}
        >
          <BackIcon />
        </button>
        <button
          type="button"
          className="iconbtn plain"
          onClick={home}
          disabled={navLocked}
          aria-label="Home"
          title={navLocked ? 'Stop the session to leave' : 'Home'}
        >
          <HomeIcon />
        </button>
        <span className="brand">VRET · {title}</span>

        <span className="grow" />

        <DeviceStatus presence={presence} />
        {/* Offered only when something is genuinely under way — a binding that merely exists is
            not a running session. */}
        {isLocked(activeStage) && view.name !== 'live' && (
          <button type="button" className="btn go sm" onClick={() => openLive(activeSessionId)}>
            Return to session
          </button>
        )}
        <span className="tiny muted">{therapist.displayName || therapist.email}</span>
        {/* Confirmed rather than immediate. This is a 27-pixel circle beside the status readouts
            a therapist checks constantly, and a mis-click on it drops them out of a console they
            may be operating a session from. */}
        <button
          type="button"
          className="avatar"
          onClick={() => setIsConfirmingSignOut(true)}
          title="Sign out"
          aria-label="Sign out"
        >
          {initials}
        </button>
      </header>

      {view.name === 'live' ? (
        <LiveSessionScreen sessionId={view.sessionId} />
      ) : (
        <main className="content">
          {view.name === 'patients' && <PatientListScreen />}
          {view.name === 'patient' && <PatientDetailScreen />}
          {view.name === 'session' && <SessionDetailScreen />}
        </main>
      )}

      {isConfirmingSignOut && (
        <Modal
          title="Sign out?"
          onClose={() => setIsConfirmingSignOut(false)}
          labelledBy="signout-title"
        >
          <div className="modal-body">
            <p className="tiny">
              The caseload and anything on screen will be cleared from this console.
            </p>
            {/*
              * Stated plainly, because the honest answer is counter-intuitive: the phone holds
              * the recording, not this window. Leaving without saying so would invite a
              * therapist to sign out believing they had stopped the session — or to stay signed
              * in at a shared machine believing they had to.
              */}
            {isLocked(activeStage) && (
              <div className="banner warn" style={{ marginTop: 12 }}>
                <div>
                  <strong>A session is still running.</strong>
                  The phone keeps recording it. Signing out only stops you watching — stop the
                  session first if that is what you meant.
                </div>
              </div>
            )}
          </div>
          <div className="modal-foot">
            <button
              type="button"
              className="btn quiet"
              onClick={() => setIsConfirmingSignOut(false)}
            >
              Stay signed in
            </button>
            {/* Dismissed as well as acted on: `App` is never unmounted by signing out — it just
                renders the sign-in screen — so a flag left set here would greet the next
                clinician with a confirmation for a sign-out they never asked for. */}
            <button
              type="button"
              className="btn stop"
              onClick={() => {
                setIsConfirmingSignOut(false)
                void signOut()
              }}
            >
              Sign out
            </button>
          </div>
        </Modal>
      )}
    </div>
  )
}

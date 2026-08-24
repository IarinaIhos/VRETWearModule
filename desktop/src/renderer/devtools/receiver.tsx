import { StrictMode, useEffect } from 'react'
import { createRoot } from 'react-dom/client'

import { deps } from '../src/composition'
import { SignInScreen } from '../src/presentation/screens/SignInScreen'
import { useAuthStore } from '../src/presentation/state/authStore'
import { useLiveStore } from '../src/presentation/state/liveStore'
import { PatientView } from '../src/video/PatientView'
import '../src/presentation/styles.css'

/**
 * THROWAWAY TEST TOOLING — the console's video panel on its own, against a scratch session.
 *
 * Only the live channel is observed (feeding `snapshot.vr` so auto-start and the headset pill
 * are exercised); the rest of the session machinery is deliberately absent so the console
 * stays clean of unrelated permission noise.
 */

const sessionId = new URLSearchParams(location.search).get('session') ?? 'verify-webrtc'

function Harness(): JSX.Element {
  const status = useAuthStore((state) => state.status)
  const therapist = useAuthStore((state) => state.therapist)

  useEffect(() => {
    useAuthStore.getState().start()
  }, [])

  useEffect(() => {
    if (therapist === null) return
    return deps().live.observe(sessionId, (snapshot) => useLiveStore.setState({ snapshot }))
  }, [therapist])

  if (status === 'restoring') return <p style={{ padding: 24 }}>Restoring sign-in…</p>
  if (therapist === null) return <SignInScreen />

  return (
    <main className="session-ground" style={{ padding: 24 }}>
      <p className="tiny" style={{ marginBottom: 12 }}>
        Receiver harness · session <code>{sessionId}</code> · {therapist.email}
      </p>
      <div className="sidebar" style={{ width: 320 }}>
        <PatientView sessionId={sessionId} />
      </div>
    </main>
  )
}

const container = document.getElementById('root')
if (container === null) throw new Error('Root element missing')
createRoot(container).render(
  <StrictMode>
    <Harness />
  </StrictMode>
)

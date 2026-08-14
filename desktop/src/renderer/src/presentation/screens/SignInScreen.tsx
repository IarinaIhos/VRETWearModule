import { useState, type FormEvent } from 'react'

import { useAuthStore } from '../state/authStore'

/**
 * Therapist sign-in.
 *
 * The only credential surface in the system — patients never sign in, and the phone is signed
 * in once at deployment and never touched again.
 */
export function SignInScreen(): JSX.Element {
  const signIn = useAuthStore((state) => state.signIn)
  const isBusy = useAuthStore((state) => state.isBusy)
  const error = useAuthStore((state) => state.error)

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')

  const submit = (event: FormEvent): void => {
    event.preventDefault()
    if (email.trim() === '' || password === '') return
    void signIn(email, password)
  }

  return (
    <div className="signin">
      <section className="signin-form">
        <div>
          <p className="eyebrow">VRET</p>
          <h1 style={{ marginTop: 6 }}>Therapist console</h1>
          <p className="muted tiny" style={{ marginTop: 4 }}>
            Only clinicians sign in. Patients are records, never accounts.
          </p>
        </div>

        <form className="stack" onSubmit={submit} style={{ maxWidth: 340 }}>
          <label className="field">
            <span>Email</span>
            <input
              type="email"
              value={email}
              autoComplete="username"
              autoFocus
              placeholder="you@clinic.eu"
              onChange={(event) => setEmail(event.target.value)}
              disabled={isBusy}
            />
          </label>

          <label className="field">
            <span>Password</span>
            <input
              type="password"
              value={password}
              autoComplete="current-password"
              onChange={(event) => setPassword(event.target.value)}
              disabled={isBusy}
            />
          </label>

          {error !== null && (
            <div className="banner crit">
              <div>
                <strong>{error}</strong>
              </div>
            </div>
          )}

          <div>
            <button type="submit" className="btn" disabled={isBusy}>
              {isBusy ? 'Signing in…' : 'Sign in'}
            </button>
          </div>
        </form>
      </section>

      <aside className="signin-art" aria-hidden="true">
        <svg viewBox="0 0 220 200">
          <circle cx="150" cy="52" r="34" fill="#E07A2C" />
          <rect x="40" y="70" width="74" height="74" rx="34" fill="#F3B7D4" />
          <path d="M92 190V118a56 56 0 0 1 112 0v72z" fill="#F5C542" />
          <rect x="52" y="128" width="62" height="62" rx="12" fill="#FCF6E9" />
          <path d="M14 190v-34a30 30 0 0 1 30-30v64z" fill="#5AA9F0" />
          <path
            d="M60 158h12l6-14 9 26 7-16 5 8h14"
            fill="none"
            stroke="#10275E"
            strokeWidth="3.4"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
          <path d="M136 44c6 6 16 6 22 0" fill="none" stroke="#10275E" strokeWidth="3.4" strokeLinecap="round" />
          <path d="M138 128c9 9 25 9 34 0" fill="none" stroke="#10275E" strokeWidth="3.4" strokeLinecap="round" />
        </svg>
      </aside>
    </div>
  )
}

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
    <main className="centered">
      <form className="card sign-in" onSubmit={submit}>
        <div>
          <h1>VRET</h1>
          <p className="muted">Therapist console</p>
        </div>

        <label>
          <span>Email</span>
          <input
            type="email"
            value={email}
            autoComplete="username"
            autoFocus
            onChange={(event) => setEmail(event.target.value)}
            disabled={isBusy}
          />
        </label>

        <label>
          <span>Password</span>
          <input
            type="password"
            value={password}
            autoComplete="current-password"
            onChange={(event) => setPassword(event.target.value)}
            disabled={isBusy}
          />
        </label>

        {error !== null && <p className="error">{error}</p>}

        <button type="submit" disabled={isBusy}>
          {isBusy ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
    </main>
  )
}

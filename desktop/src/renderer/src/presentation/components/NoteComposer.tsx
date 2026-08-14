import { useState, type FormEvent } from 'react'

interface Props {
  readonly placeholder: string
  readonly submitLabel: string
  readonly tone?: 'default' | 'go' | undefined
  readonly onSubmit: (text: string) => Promise<void>
}

/**
 * Writing a note.
 *
 * Always visible rather than behind a button: a therapist who has to open something to write a
 * note during a session will not write it. The field clears optimistically because the write is
 * queued locally by Firestore and lands whenever the network allows — making the clinician wait
 * on a round trip mid-session would be the wrong trade.
 */
export function NoteComposer({
  placeholder,
  submitLabel,
  tone = 'default',
  onSubmit
}: Props): JSX.Element {
  const [text, setText] = useState('')
  const [error, setError] = useState<string | null>(null)

  const submit = (event: FormEvent): void => {
    event.preventDefault()
    const trimmed = text.trim()
    if (trimmed === '') return

    setText('')
    setError(null)
    void onSubmit(trimmed).catch(() => {
      // Restored rather than discarded — losing a clinician's words is not an acceptable
      // failure mode, even for a write that should not fail.
      setText(trimmed)
      setError('That note was not saved. Try again.')
    })
  }

  return (
    <form className="stack" style={{ gap: 6 }} onSubmit={submit}>
      <div className="composer">
        <input
          type="text"
          value={text}
          placeholder={placeholder}
          onChange={(event) => setText(event.target.value)}
          aria-label={placeholder}
        />
        <button
          type="submit"
          className={tone === 'go' ? 'btn go sm' : 'btn sm'}
          disabled={text.trim() === ''}
        >
          {submitLabel}
        </button>
      </div>
      {error !== null && <span className="tiny" style={{ color: 'var(--red)' }}>{error}</span>}
    </form>
  )
}

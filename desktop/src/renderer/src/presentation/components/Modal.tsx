import { useEffect, useRef, type ReactNode } from 'react'

/**
 * A modal dialog.
 *
 * Hand-rolled rather than `<dialog>`: the native element is opened by an imperative
 * `showModal()` call, which means keeping a DOM method and React's render in agreement about
 * whether the thing is open. That is a synchronisation problem this screen does not need, and
 * what the native element buys — a backdrop and Escape — is the small part of the job.
 *
 * Deliberately not closed by clicking the backdrop. The dialogs here hold typed clinical detail,
 * and a stray click beside a form is not a decision to discard what is in it.
 */
export function Modal({
  title,
  description,
  onClose,
  children,
  labelledBy
}: {
  readonly title: string
  readonly description?: string
  readonly onClose: () => void
  readonly children: ReactNode
  readonly labelledBy: string
}): JSX.Element {
  const surface = useRef<HTMLDivElement>(null)

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') onClose()
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [onClose])

  /*
   * Focus moves into the dialog on open, so a keyboard user's next Tab lands on the form rather
   * than continuing through the page behind it. The surface itself is the target — the first
   * field would be wrong for a confirmation, where the default action should not be one keypress
   * away from a therapist who was reaching for something else.
   */
  useEffect(() => {
    surface.current?.focus()
  }, [])

  return (
    <div className="scrim">
      <div
        className="modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby={labelledBy}
        ref={surface}
        tabIndex={-1}
      >
        <div className="modal-head">
          <h2 id={labelledBy}>{title}</h2>
          {description !== undefined && <p className="tiny muted">{description}</p>}
        </div>
        {children}
      </div>
    </div>
  )
}

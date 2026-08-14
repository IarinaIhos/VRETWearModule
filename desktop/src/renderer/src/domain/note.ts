/**
 * Clinical notes.
 *
 * Two kinds, deliberately kept apart. The patient's standing clinical summary — phobia type,
 * treatment goal, how they respond — is *edited*, because it should always read as currently
 * true. Notes are *appended*: dated, attributed, never rewritten. Collapsing them into one field
 * would mean either losing the history on every update, or making a clinician read months of
 * entries to learn one fact.
 */

export interface PatientNote {
  readonly id: string
  readonly text: string
  readonly authorId: string
  readonly authorName: string
  readonly writtenAtMs: number
}

/**
 * A note taken during a session.
 *
 * Carries **both** clocks on purpose. The elapsed time is what places it against the charts —
 * "patient visibly tensed" at 11:20 sits beside the RMSSD collapse at 11:20. The wall clock is
 * what survives independently of a `startedAt` that pausing makes ambiguous, and is what a
 * clinical record needs to say when something was written.
 */
export interface SessionNote {
  readonly id: string
  readonly text: string
  readonly authorId: string
  readonly authorName: string
  readonly writtenAtMs: number
  /** Milliseconds since the session started, or null for a note added after it ended. */
  readonly elapsedMs: number | null
}

export function isClosingNote(note: SessionNote): boolean {
  return note.elapsedMs === null
}

/** Newest first for the patient record; a clinician reads the latest first. */
export function newestFirst(notes: readonly PatientNote[]): readonly PatientNote[] {
  return [...notes].sort((a, b) => b.writtenAtMs - a.writtenAtMs)
}

/**
 * Session notes read in the order they happened, with any closing note last — it was written
 * about the session as a whole rather than a moment in it.
 */
export function inSessionOrder(notes: readonly SessionNote[]): readonly SessionNote[] {
  return [...notes].sort((a, b) => {
    if (a.elapsedMs === null) return 1
    if (b.elapsedMs === null) return -1
    return a.elapsedMs - b.elapsedMs
  })
}

import { useCallback, useEffect, useRef, useState } from 'react'

import { openRecordingLogEntry } from './signalling'

/**
 * Local recording of the received stream — a deliberate, consent-gated act.
 *
 * The rules are enforced as behaviour, not documentation: recording can only start on a live
 * stream, only after the caller has walked through the consent confirmation (owned by the
 * component, never remembered across sessions), and the file goes to LOCAL DISK only. Nothing
 * video-shaped is ever uploaded anywhere — not Firebase Storage, not any bucket. Cloud archival
 * would be a separate decision with a data-processing agreement behind it, not a flag here.
 *
 * What lands on disk is what the THERAPIST received, stalls and drops included — evidence of
 * the observed session, not a pristine capture of what the headset rendered.
 *
 * Chunks accumulate on a ~1 s timeslice so a crash loses at most the last second, and every
 * way a recording can end — stop button, stale stream, restart, unmount — stops and SAVES it.
 * A recording is never silently discarded and never silently spans a renegotiation: the
 * MediaRecorder is bound to one MediaStream, and a new negotiation is a new stream.
 */

const TIMESLICE_MS = 1_000

/** ~1–2 GB/hour at 960×540; surfaced so the therapist can see the file growing. */
export function formatBytes(bytes: number): string {
  if (bytes >= 1_000_000_000) return `${(bytes / 1_000_000_000).toFixed(2)} GB`
  if (bytes >= 1_000_000) return `${Math.round(bytes / 1_000_000)} MB`
  return `${Math.round(bytes / 1_000)} kB`
}

export interface Recorder {
  readonly recording: boolean
  readonly elapsedMs: number
  readonly bytes: number
  /** Where the last recording went, for the one line of UI that confirms it. */
  readonly savedNote: string | null
  readonly error: string | null
  /** Requires a live stream; the consent gate is the caller's and precedes this. */
  readonly start: () => void
  readonly stop: () => void
}

export function useRecorder(
  sessionId: string,
  byUid: string | null,
  stream: MediaStream | null
): Recorder {
  const [recording, setRecording] = useState(false)
  const [elapsedMs, setElapsedMs] = useState(0)
  const [bytes, setBytes] = useState(0)
  const [savedNote, setSavedNote] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const recorderRef = useRef<MediaRecorder | null>(null)
  const chunksRef = useRef<Blob[]>([])
  const closeLogRef = useRef<(() => Promise<void>) | null>(null)

  const stop = useCallback((): void => {
    const recorder = recorderRef.current
    if (recorder !== null && recorder.state !== 'inactive') recorder.stop()
  }, [])

  const start = useCallback((): void => {
    if (recorderRef.current !== null || stream === null || byUid === null) return

    const mimeType = pickMimeType()
    if (mimeType === null) {
      setError('This build cannot encode WebM video.')
      return
    }

    let recorder: MediaRecorder
    try {
      recorder = new MediaRecorder(stream, { mimeType })
    } catch (recorderError) {
      setError(
        recorderError instanceof Error ? recorderError.message : 'Could not start recording.'
      )
      return
    }

    chunksRef.current = []
    setBytes(0)
    setElapsedMs(0)
    setSavedNote(null)
    setError(null)

    recorder.ondataavailable = (event) => {
      if (event.data.size > 0) {
        chunksRef.current.push(event.data)
        setBytes((current) => current + event.data.size)
      }
    }
    recorder.onstop = () => {
      recorderRef.current = null
      setRecording(false)

      // Metadata only, and closed even when saving fails — the audit says a recording was
      // made, not that a file reached disk.
      const closeLog = closeLogRef.current
      closeLogRef.current = null
      if (closeLog !== null) void closeLog().catch((logError) => {
        console.error('Could not close the recording log entry', logError)
      })

      const chunks = chunksRef.current
      chunksRef.current = []
      if (chunks.length === 0) return
      void saveRecording(chunks, sessionId)
        .then((note) => setSavedNote(note))
        .catch((saveError) => {
          setError(
            saveError instanceof Error ? saveError.message : 'Could not save the recording.'
          )
        })
    }

    recorderRef.current = recorder
    recorder.start(TIMESLICE_MS)
    setRecording(true)

    void openRecordingLogEntry(sessionId, byUid)
      .then((close) => {
        closeLogRef.current = close
      })
      .catch((logError) => {
        // The recording continues: the log is an audit aid, and refusing to record because a
        // metadata write failed would cost the clinical evidence to preserve a footnote.
        console.error('Could not open the recording log entry', logError)
      })
  }, [sessionId, byUid, stream])

  // Elapsed clock, running only while recording.
  useEffect(() => {
    if (!recording) return
    const startedAt = Date.now()
    setElapsedMs(0)
    const timer = window.setInterval(() => setElapsedMs(Date.now() - startedAt), 1_000)
    return () => window.clearInterval(timer)
  }, [recording])

  /*
   * Forced stops. A recorder outliving its stream would record silence-shaped nothing, and one
   * spanning a renegotiation would silently splice two streams into one file — so any change
   * of stream, and unmount, stops and saves. The onstop handler owns the saving, so this fires
   * it and nothing else.
   */
  useEffect(() => {
    return () => {
      const recorder = recorderRef.current
      if (recorder !== null && recorder.state !== 'inactive') recorder.stop()
    }
  }, [stream])

  return { recording, elapsedMs, bytes, savedNote, error, start, stop }
}

function pickMimeType(): string | null {
  // H.264 in WebM where the platform offers it, VP8 otherwise — mirroring the stream's own
  // codec preference. Plain video/webm lets the browser choose as the last resort.
  for (const candidate of ['video/webm;codecs=h264', 'video/webm;codecs=vp8', 'video/webm']) {
    if (MediaRecorder.isTypeSupported(candidate)) return candidate
  }
  return null
}

/** The slice of the File System Access API this uses, declared structurally so the build does
 * not depend on lib.dom carrying the WICG types. */
interface SaveFilePicker {
  (options: {
    suggestedName: string
    types: readonly { description: string; accept: Record<string, readonly string[]> }[]
  }): Promise<{
    createWritable(): Promise<{ write(data: Blob): Promise<void>; close(): Promise<void> }>
  }>
}

async function saveRecording(chunks: Blob[], sessionId: string): Promise<string> {
  const blob = new Blob(chunks, { type: 'video/webm' })
  // Colons are not legal in Windows filenames, so the ISO stamp is flattened.
  const stamp = new Date().toISOString().replace(/[:.]/g, '-')
  const filename = `vret_${sessionId}_${stamp}.webm`

  const picker = (window as { showSaveFilePicker?: SaveFilePicker }).showSaveFilePicker
  if (picker !== undefined) {
    try {
      const handle = await picker({
        suggestedName: filename,
        types: [{ description: 'WebM video', accept: { 'video/webm': ['.webm'] } }]
      })
      const writable = await handle.createWritable()
      await writable.write(blob)
      await writable.close()
      return `Saved ${filename}`
    } catch {
      /*
       * Forced stops (stale, restart, unmount) carry no user gesture, so the picker refuses;
       * and a cancelled dialog must still not discard clinical evidence. Both fall through to
       * a plain download, which lands without asking.
       */
    }
  }

  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000)
  return `Saved ${filename} via download`
}

import { onChildAdded, onValue, push, ref, serverTimestamp, set, update } from 'firebase/database'

import { realtimeDatabase } from '@infrastructure/firebase/firebase'

/**
 * The signalling half of VIDEO CONTRACT v1.
 *
 * Firebase carries ONLY the signalling JSON under `webrtc/{sessionId}` — the video itself is a
 * direct peer connection over the clinic LAN and never touches the database. Every message
 * written or read here carries a `negotiationId`, and the caller ignores any message whose id
 * is not the current one. That is the contract's entire staleness rule; nothing here compares
 * timestamps or tries to be cleverer than the UUID.
 *
 * This file is the video module's whole Firebase surface, kept in one place deliberately: the
 * rest of the module speaks WebRTC and React, and swapping the signalling transport would be a
 * change here and nowhere else.
 */

const WEBRTC = 'webrtc'

export type Unsubscribe = () => void

/** Unity's offer as published to `webrtc/{sessionId}/offer`. */
export interface OfferMessage {
  readonly negotiationId: string
  readonly sdp: string
}

/** One ICE candidate from `webrtc/{sessionId}/vrCandidates`. */
export interface IceMessage {
  readonly negotiationId: string
  readonly candidate: string
  readonly sdpMid: string | null
  readonly sdpMLineIndex: number | null
}

/**
 * Asks the headset to (re)start video. A fresh `negotiationId` here supersedes every message
 * of any older negotiation — Unity tears its peer down and offers anew with this id.
 */
export async function writeRequest(sessionId: string, negotiationId: string): Promise<void> {
  try {
    await set(ref(realtimeDatabase(), `${WEBRTC}/${sessionId}/request`), {
      negotiationId,
      requestedAt: serverTimestamp()
    })
  } catch (error) {
    throw new Error(friendlyMessage(error))
  }
}

/**
 * Follows the offer node. Fires with null for an absent or malformed node — including the
 * leftover offer of a previous negotiation, which the caller discards by id anyway.
 */
export function observeOffer(
  sessionId: string,
  listener: (offer: OfferMessage | null) => void
): Unsubscribe {
  return onValue(
    ref(realtimeDatabase(), `${WEBRTC}/${sessionId}/offer`),
    (snapshot) => {
      const data = asRecord(snapshot.val())
      const negotiationId = data?.['negotiationId']
      const sdp = data?.['sdp']
      listener(
        typeof negotiationId === 'string' && typeof sdp === 'string'
          ? { negotiationId, sdp }
          : null
      )
    },
    (error) => {
      // A refused read means the `webrtc` rules block is not deployed — without it the path
      // denies by default and the panel would wait forever looking merely idle.
      console.error(`Video offer subscription failed for session ${sessionId}`, error)
      listener(null)
    }
  )
}

export async function writeAnswer(
  sessionId: string,
  negotiationId: string,
  sdp: string
): Promise<void> {
  try {
    await set(ref(realtimeDatabase(), `${WEBRTC}/${sessionId}/answer`), {
      negotiationId,
      sdp,
      at: serverTimestamp()
    })
  } catch (error) {
    throw new Error(friendlyMessage(error))
  }
}

/**
 * Streams the headset's ICE candidates as they are pushed. `onChildAdded` replays existing
 * children on subscribe, so candidates of earlier negotiations arrive too — the id filter in
 * the caller is what discards them, per the contract.
 */
export function observeVrCandidates(
  sessionId: string,
  listener: (message: IceMessage) => void
): Unsubscribe {
  return onChildAdded(
    ref(realtimeDatabase(), `${WEBRTC}/${sessionId}/vrCandidates`),
    (snapshot) => {
      const data = asRecord(snapshot.val())
      if (data === null) return
      const negotiationId = data['negotiationId']
      const candidate = data['candidate']
      if (typeof negotiationId !== 'string' || typeof candidate !== 'string') return
      listener({
        negotiationId,
        candidate,
        sdpMid: typeof data['sdpMid'] === 'string' ? data['sdpMid'] : null,
        sdpMLineIndex: typeof data['sdpMLineIndex'] === 'number' ? data['sdpMLineIndex'] : null
      })
    },
    (error) => {
      console.error(`VR candidate subscription failed for session ${sessionId}`, error)
    }
  )
}

export async function pushReactCandidate(
  sessionId: string,
  negotiationId: string,
  candidate: RTCIceCandidate
): Promise<void> {
  // RTDB drops null-valued keys rather than storing them; Unity reads an absent sdpMid as null,
  // which is also what it means here.
  await push(ref(realtimeDatabase(), `${WEBRTC}/${sessionId}/reactCandidates`), {
    negotiationId,
    candidate: candidate.candidate,
    sdpMid: candidate.sdpMid,
    sdpMLineIndex: candidate.sdpMLineIndex
  })
}

/**
 * The audit trail of a recording: metadata ONLY, never video. Opened when the recording starts
 * so a crash mid-recording still leaves evidence one was made; the returned closer stamps
 * `stoppedAt` on the same entry.
 */
export async function openRecordingLogEntry(
  sessionId: string,
  byUid: string
): Promise<() => Promise<void>> {
  const entry = push(ref(realtimeDatabase(), `${WEBRTC}/${sessionId}/recordingLog`))
  await set(entry, { startedAt: serverTimestamp(), byUid })
  return async () => {
    await update(entry, { stoppedAt: serverTimestamp() })
  }
}

/**
 * The one refusal a therapist can act on: the `webrtc` block missing from the database rules
 * denies everything here, and `PERMISSION_DENIED` would read as a sign-in problem instead.
 */
function friendlyMessage(error: unknown): string {
  const text = error instanceof Error ? error.message : String(error)
  if (/permission[_ ]denied/i.test(text)) {
    return (
      'The database refused the video signalling write. The `webrtc` rules block is likely ' +
      'not deployed — see docs/WEBRTC_VIDEO.md — or this session has no entry in `sessionIndex`.'
    )
  }
  return text === '' ? 'Could not reach the signalling channel.' : text
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null
}

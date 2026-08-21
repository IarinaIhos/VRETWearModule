import { useCallback, useEffect, useRef, useState } from 'react'

import {
  observeOffer,
  observeVrCandidates,
  pushReactCandidate,
  writeAnswer,
  writeRequest,
  type Unsubscribe
} from './signalling'

/**
 * The receiving half of VIDEO CONTRACT v1: React requests, Unity offers and sends.
 *
 * One negotiation at a time. `start()` mints a fresh UUID, tears down whatever peer existed,
 * and every signalling message is judged against that id alone — a message with any other id
 * is ignored, which is the contract's whole staleness rule. Two rapid restarts therefore leave
 * exactly one live negotiation: the second `start()` closes the first peer, and the first
 * negotiation's late offer and candidates fail the id check.
 *
 * Staleness is decided by FRAME ARRIVAL ONLY. `connectionState` and Unity's `videoStreaming`
 * flag both keep claiming health while a picture is frozen, and a therapist who mistakes a
 * frozen frame for a calm patient has been actively misled. So the panel's overlay is driven
 * by `requestVideoFrameCallback` (falling back to polling `framesDecoded` from getStats), and
 * the status flags are rendered beside the video as secondary indicators, never as the verdict.
 */

/** No new frame for this long means the picture is stale, whatever the flags claim. */
const STALE_AFTER_MS = 2_000
const STALE_POLL_MS = 250
/** Cadence of the getStats fallback when requestVideoFrameCallback is unavailable. */
const FRAME_STATS_POLL_MS = 500
const DIAGNOSTICS_POLL_MS = 2_000

export type VideoPhase = 'idle' | 'requesting' | 'connecting' | 'streaming' | 'failed'

export interface SessionVideo {
  readonly phase: VideoPhase
  /** True while frames have stopped arriving for over 2 s on a stream that had them. */
  readonly stale: boolean
  readonly stream: MediaStream | null
  readonly negotiationId: string | null
  /** Secondary indicator only — never drives the stale overlay. */
  readonly connectionState: RTCPeerConnectionState | null
  readonly iceConnectionState: RTCIceConnectionState | null
  /** Dev diagnostics: local candidate type of the selected pair. Must never be `relay`. */
  readonly candidatePairType: string | null
  readonly error: string | null
  readonly start: () => void
  /** Attach to the `<video>` element; the hook wires srcObject and the frame watcher. */
  readonly videoRef: (element: HTMLVideoElement | null) => void
}

/** The WICG API Chromium ships but the TS lib may not declare; accessed structurally. */
interface FrameCallbackCapable {
  requestVideoFrameCallback(callback: () => void): number
  cancelVideoFrameCallback(handle: number): void
}

export function useSessionVideo(sessionId: string): SessionVideo {
  const [phase, setPhase] = useState<VideoPhase>('idle')
  const [stale, setStale] = useState(false)
  const [stream, setStream] = useState<MediaStream | null>(null)
  const [negotiationId, setNegotiationId] = useState<string | null>(null)
  const [connectionState, setConnectionState] = useState<RTCPeerConnectionState | null>(null)
  const [iceConnectionState, setIceConnectionState] = useState<RTCIceConnectionState | null>(
    null
  )
  const [candidatePairType, setCandidatePairType] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [videoElement, setVideoElement] = useState<HTMLVideoElement | null>(null)

  const pcRef = useRef<RTCPeerConnection | null>(null)
  const currentIdRef = useRef<string | null>(null)
  const unsubOfferRef = useRef<Unsubscribe | null>(null)
  const unsubCandidatesRef = useRef<Unsubscribe | null>(null)
  /** Remote candidates that arrived before setRemoteDescription completed. */
  const bufferedCandidatesRef = useRef<RTCIceCandidateInit[]>([])
  const answeredRef = useRef(false)
  /** Stale is only meaningful once this negotiation has shown at least one frame. */
  const seenFrameRef = useRef(false)
  const lastFrameAtRef = useRef(0)

  const teardownPeer = useCallback((): void => {
    unsubOfferRef.current?.()
    unsubCandidatesRef.current?.()
    unsubOfferRef.current = null
    unsubCandidatesRef.current = null
    pcRef.current?.close()
    pcRef.current = null
    bufferedCandidatesRef.current = []
    answeredRef.current = false
    seenFrameRef.current = false
  }, [])

  const answerOffer = useCallback(
    async (pc: RTCPeerConnection, id: string, sdp: string): Promise<void> => {
      try {
        await pc.setRemoteDescription({ type: 'offer', sdp })
        if (currentIdRef.current !== id) return

        // Flush what arrived early; later candidates apply directly because remoteDescription
        // is now set. A single bad candidate is logged, not fatal — ICE tolerates gaps.
        const buffered = bufferedCandidatesRef.current
        bufferedCandidatesRef.current = []
        for (const candidate of buffered) {
          try {
            await pc.addIceCandidate(candidate)
          } catch (candidateError) {
            console.error('Discarded an unusable VR candidate', candidateError)
          }
        }

        // Unity's offer is sendonly, so the transceiver answers recvonly by itself. Codec
        // preference (H.264 first) is expressed in the OFFER's ordering per the contract —
        // the answering side has nothing to reorder.
        const answer = await pc.createAnswer()
        await pc.setLocalDescription(answer)
        if (currentIdRef.current !== id) return
        await writeAnswer(sessionId, id, answer.sdp ?? '')
        setPhase('connecting')
      } catch (answerError) {
        // A superseded negotiation's peer is closed mid-await; that failure is the teardown
        // working, not a fault to report.
        if (currentIdRef.current !== id) return
        setPhase('failed')
        setError(
          answerError instanceof Error ? answerError.message : 'Could not answer the offer.'
        )
      }
    },
    [sessionId]
  )

  const start = useCallback((): void => {
    teardownPeer()

    const id = crypto.randomUUID()
    currentIdRef.current = id
    setNegotiationId(id)
    setStream(null)
    setStale(false)
    setError(null)
    setConnectionState(null)
    setIceConnectionState(null)
    setCandidatePairType(null)
    setPhase('requesting')

    /*
     * Exactly one public STUN and NEVER a TURN server. A relay would route therapy video
     * through a third party, which is a privacy decision no one gets to make by editing this
     * array. On the clinic LAN the host candidates connect on their own; STUN is harmless
     * belt-and-braces for odd subnet layouts.
     */
    const pc = new RTCPeerConnection({
      iceServers: [{ urls: 'stun:stun.l.google.com:19302' }]
    })
    pcRef.current = pc

    pc.onicecandidate = (event) => {
      if (event.candidate === null || currentIdRef.current !== id) return
      void pushReactCandidate(sessionId, id, event.candidate).catch((candidateError) => {
        console.error('Could not publish a local candidate', candidateError)
      })
    }

    pc.ontrack = (event) => {
      if (currentIdRef.current !== id) return
      setStream(event.streams[0] ?? new MediaStream([event.track]))
    }

    pc.onconnectionstatechange = () => {
      if (currentIdRef.current !== id) return
      setConnectionState(pc.connectionState)
      if (pc.connectionState === 'failed') setPhase('failed')
    }

    pc.oniceconnectionstatechange = () => {
      if (currentIdRef.current !== id) return
      setIceConnectionState(pc.iceConnectionState)
    }

    unsubCandidatesRef.current = observeVrCandidates(sessionId, (message) => {
      // The staleness rule: any other negotiation's candidate is ignored, including the
      // replayed children of past negotiations that onChildAdded delivers on subscribe.
      if (message.negotiationId !== id || pcRef.current !== pc) return
      const candidate: RTCIceCandidateInit = {
        candidate: message.candidate,
        sdpMid: message.sdpMid,
        sdpMLineIndex: message.sdpMLineIndex
      }
      if (pc.remoteDescription === null) {
        bufferedCandidatesRef.current.push(candidate)
        return
      }
      void pc.addIceCandidate(candidate).catch((candidateError) => {
        console.error('Discarded an unusable VR candidate', candidateError)
      })
    })

    unsubOfferRef.current = observeOffer(sessionId, (offer) => {
      if (offer === null || offer.negotiationId !== id) return
      // onValue re-fires on any node change; one answer per negotiation.
      if (answeredRef.current) return
      answeredRef.current = true
      void answerOffer(pc, id, offer.sdp)
    })

    void writeRequest(sessionId, id).catch((requestError) => {
      if (currentIdRef.current !== id) return
      setPhase('failed')
      setError(requestError instanceof Error ? requestError.message : 'Could not start video.')
    })
  }, [sessionId, teardownPeer, answerOffer])

  // Leaked listeners on `webrtc` are the classic source of ghost renegotiations — unmount and
  // session change both tear everything down.
  useEffect(() => {
    return () => {
      currentIdRef.current = null
      teardownPeer()
    }
  }, [sessionId, teardownPeer])

  const videoRef = useCallback((element: HTMLVideoElement | null): void => {
    setVideoElement(element)
  }, [])

  /*
   * The frame watcher: srcObject wiring plus the only authority on staleness.
   *
   * Each decoded frame stamps `lastFrameAtRef`; a poller declares stale when the stamp ages
   * past 2 s. First frame of a negotiation also flips the phase to `streaming` — arrival of
   * pixels, not a state flag, is what "it works" means here.
   */
  useEffect(() => {
    const element = videoElement
    if (element === null) return
    element.srcObject = stream
    if (stream === null) return

    let cancelled = false
    lastFrameAtRef.current = Date.now()

    const onFrame = (): void => {
      lastFrameAtRef.current = Date.now()
      seenFrameRef.current = true
      setStale(false)
      setPhase((current) => (current === 'streaming' ? current : 'streaming'))
    }

    const capable =
      'requestVideoFrameCallback' in element
        ? (element as unknown as FrameCallbackCapable)
        : null
    let frameHandle: number | null = null
    let statsTimer: number | null = null

    if (capable !== null) {
      const arm = (): void => {
        frameHandle = capable.requestVideoFrameCallback(() => {
          if (cancelled) return
          onFrame()
          arm()
        })
      }
      arm()
    } else {
      let lastFramesDecoded = -1
      statsTimer = window.setInterval(() => {
        const pc = pcRef.current
        if (pc === null) return
        void framesDecoded(pc).then((count) => {
          if (cancelled || count === null) return
          if (count > lastFramesDecoded) {
            lastFramesDecoded = count
            onFrame()
          }
        })
      }, FRAME_STATS_POLL_MS)
    }

    const staleTimer = window.setInterval(() => {
      if (!seenFrameRef.current) return
      setStale(Date.now() - lastFrameAtRef.current > STALE_AFTER_MS)
    }, STALE_POLL_MS)

    return () => {
      cancelled = true
      if (frameHandle !== null) capable?.cancelVideoFrameCallback(frameHandle)
      if (statsTimer !== null) window.clearInterval(statsTimer)
      window.clearInterval(staleTimer)
      element.srcObject = null
    }
  }, [videoElement, stream])

  // Dev-only diagnostics: the selected candidate pair must be host or srflx. `relay` cannot
  // happen with no TURN server configured, so seeing one is a bug by definition.
  useEffect(() => {
    if (!import.meta.env.DEV) return
    const timer = window.setInterval(() => {
      const pc = pcRef.current
      if (pc === null || pc.connectionState !== 'connected') return
      void selectedPairType(pc).then((type) => setCandidatePairType(type))
    }, DIAGNOSTICS_POLL_MS)
    return () => window.clearInterval(timer)
  }, [])

  return {
    phase,
    stale,
    stream,
    negotiationId,
    connectionState,
    iceConnectionState,
    candidatePairType,
    error,
    start,
    videoRef
  }
}

async function framesDecoded(pc: RTCPeerConnection): Promise<number | null> {
  const stats = await pc.getStats()
  let frames: number | null = null
  stats.forEach((report) => {
    const data = report as { type?: string; kind?: string; framesDecoded?: number }
    if (data.type === 'inbound-rtp' && data.kind === 'video') {
      frames = typeof data.framesDecoded === 'number' ? data.framesDecoded : null
    }
  })
  return frames
}

async function selectedPairType(pc: RTCPeerConnection): Promise<string | null> {
  const stats = await pc.getStats()
  let pairId: string | null = null
  stats.forEach((report) => {
    const data = report as { type?: string; selectedCandidatePairId?: string }
    if (data.type === 'transport' && typeof data.selectedCandidatePairId === 'string') {
      pairId = data.selectedCandidatePairId
    }
  })
  let localCandidateId: string | null = null
  stats.forEach((report) => {
    const data = report as { id?: string; localCandidateId?: string }
    if (pairId !== null && data.id === pairId) {
      localCandidateId = data.localCandidateId ?? null
    }
  })
  let type: string | null = null
  stats.forEach((report) => {
    const data = report as { id?: string; candidateType?: string }
    if (localCandidateId !== null && data.id === localCandidateId) {
      type = data.candidateType ?? null
    }
  })
  return type
}

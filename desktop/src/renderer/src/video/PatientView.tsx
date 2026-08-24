import { useEffect, useState } from 'react'

import { Modal } from '../presentation/components/Modal'
import { formatClock } from '../presentation/format'
import { useAuthStore } from '../presentation/state/authStore'
import { useLiveStore } from '../presentation/state/liveStore'

import { useRecorder, formatBytes } from './useRecorder'
import { useSessionVideo } from './useSessionVideo'

/**
 * The therapist's window into the patient's experience — the live headset view, received
 * peer-to-peer over the clinic LAN per VIDEO CONTRACT v1.
 *
 * This component and its two hooks are the video feature in its entirety; nothing outside
 * `src/video/` speaks WebRTC. It is deliberately a vertical slice rather than a port in
 * `composition.ts`: the signalling adapter, the peer machinery and this surface change
 * together or not at all, and the seam for swapping the transport is `signalling.ts`.
 *
 * The one clinically load-bearing rule of this UI: the STALE overlay is driven by frame
 * arrival alone. The connection state and Unity's `videoStreaming` flag are shown beside the
 * video as claims, because that is all they are — both keep reporting health over a frozen
 * picture.
 */
export function PatientView({ sessionId }: { readonly sessionId: string }): JSX.Element {
  const therapist = useAuthStore((state) => state.therapist)
  const vr = useLiveStore((state) => state.snapshot.vr)

  const video = useSessionVideo(sessionId)
  const recorder = useRecorder(sessionId, therapist?.id ?? null, video.stream)

  /*
   * The consent gate. Confirmed once per session view and NEVER persisted — a new session, or
   * even reopening this one, asks again. Auto-recording, or remembering consent across
   * sessions, is exactly what this state being local prevents.
   */
  const [consented, setConsented] = useState(false)
  const [confirming, setConfirming] = useState(false)
  useEffect(() => {
    setConsented(false)
    setConfirming(false)
  }, [sessionId])

  /*
   * Auto-start once the headset reports in, at most once per view — the therapist should not
   * have to press a button to see what the patient sees. The button stays regardless: it is
   * the retry control, and a therapist must never be without one.
   */
  const headsetAttached = vr !== null
  const neverNegotiated = video.negotiationId === null
  useEffect(() => {
    // Keyed on "no negotiation yet" rather than a ref: the hook clears its negotiation on
    // teardown, so React's dev-mode double mount lands on a clean start instead of a closed
    // peer that nothing will ever restart.
    if (!headsetAttached || !neverNegotiated || video.phase !== 'idle') return
    video.start()
  }, [headsetAttached, neverNegotiated, video.phase, video.start])

  // A stale stream stops the recording and saves it — recording a frozen frame is recording
  // nothing, and the file must never be lost to the freeze that ended it.
  useEffect(() => {
    if (video.stale) recorder.stop()
  }, [video.stale, recorder.stop])

  const live = video.phase === 'streaming' && !video.stale
  const showStale = video.stale
  const showFailed = !showStale && video.phase === 'failed'
  // Connected for seconds with no frame is a different fact from "still connecting": the
  // transport is fine and the headset is sending nothing — the therapist should know which.
  const showSilent = !showStale && video.phase === 'connecting' && video.connectedWithoutFrames
  const showConnecting =
    !showStale && !showSilent && (video.phase === 'requesting' || video.phase === 'connecting')
  const showIdle = video.phase === 'idle'

  const startLabel = video.phase === 'idle' ? 'Start video' : 'Restart video'

  const onRecordPress = (): void => {
    if (recorder.recording) {
      recorder.stop()
      return
    }
    if (consented) recorder.start()
    else setConfirming(true)
  }

  return (
    <div className="dash-panel video-panel">
      <div className="card-head">
        <h3>Patient view</h3>
        {/* Secondary indicators: what the transport and the headset CLAIM, in one line of
            small text. The overlay on the picture is the only verdict. */}
        <span
          className="tiny muted video-status"
          title="Connection state and the headset's own report — claims, not proof of moving pictures"
        >
          {video.connectionState ?? 'no connection'}
          {vr !== null && ` · ${vr.videoStreaming ? 'headset streaming' : 'headset not streaming'}`}
        </span>
      </div>

      <div className="video-frame">
        {/* muted is required for autoplay; the contract carries no audio track anyway. */}
        <video ref={video.videoRef} autoPlay playsInline muted />

        {(import.meta.env.DEV || showSilent) && video.negotiationId !== null && (
          <div className="video-diag">
            {video.negotiationId.slice(0, 8)} · ice {video.iceConnectionState ?? '—'}
            {video.inbound !== null &&
              ` · rx ${video.inbound.packetsReceived} pkts / ${video.inbound.framesReceived} fr` +
                ` / ${video.inbound.framesDecoded} dec · ${video.inbound.codec ?? '?'}` +
                (video.inbound.trackMuted === true ? ' · track muted' : '')}
            {' · '}pair{' '}
            {video.candidatePairType === null ? (
              '—'
            ) : video.candidatePairType === 'relay' ? (
              // Impossible without a TURN server, which this build never configures — seeing
              // this is a bug by definition, and it should be unmissable.
              <strong style={{ color: '#ff6b5e' }}>RELAY — BUG</strong>
            ) : (
              video.candidatePairType
            )}
            {vr?.videoDebug != null && ` · tx ${vr.videoDebug}`}
          </div>
        )}

        {recorder.recording && (
          <div className="rec-indicator">
            <span className="rec-dot" />
            REC {formatClock(recorder.elapsedMs)} · {formatBytes(recorder.bytes)}
          </div>
        )}

        {showStale && (
          <div className="video-overlay">
            <div className="stack" style={{ alignItems: 'center', gap: 8 }}>
              <strong className="video-stale-title">VIDEO STALE</strong>
              <span className="tiny">Frames stopped — this may be a frozen moment.</span>
              <button type="button" className="btn stop sm" onClick={video.start}>
                Restart video
              </button>
            </div>
          </div>
        )}

        {showFailed && (
          <div className="video-overlay">
            <div className="stack" style={{ alignItems: 'center', gap: 8 }}>
              <strong>Video connection failed</strong>
              {video.error !== null && <span className="tiny">{video.error}</span>}
              <button type="button" className="btn white sm" onClick={video.start}>
                Restart video
              </button>
            </div>
          </div>
        )}

        {showConnecting && (
          <div className="video-overlay">
            <div className="stack" style={{ alignItems: 'center', gap: 8 }}>
              <span className="tiny">Connecting to the headset&hellip;</span>
              {/* The retry control lives on every non-live state — a therapist must never
                  be left waiting on a spinner with nothing to press. */}
              <button type="button" className="btn white sm" onClick={video.start}>
                Restart video
              </button>
            </div>
          </div>
        )}

        {showSilent && (
          <div className="video-overlay">
            <div className="stack" style={{ alignItems: 'center', gap: 8 }}>
              <strong>Connected, but no video is arriving</strong>
              <span className="tiny">
                {video.inbound === null || video.inbound.packetsReceived === 0
                  ? 'The headset is not sending any frames.'
                  : `Packets arrive (${video.inbound.codec ?? 'unknown codec'}) but none decode.`}
              </span>
              {/* The sender's own stats line (from /live): src: is frames captured on the
                  headset, enc: frames encoded — tells apart capture-dead and encoder-dead. */}
              {vr?.videoDebug != null && (
                <span className="tiny muted">headset reports: {vr.videoDebug}</span>
              )}
              <button type="button" className="btn white sm" onClick={video.start}>
                Restart video
              </button>
            </div>
          </div>
        )}

        {showIdle && (
          <div className="video-overlay">
            <div className="stack" style={{ alignItems: 'center', gap: 8 }}>
              <span className="tiny">
                {headsetAttached
                  ? 'Not streaming.'
                  : 'Starts by itself once a headset reports in.'}
              </span>
              <button type="button" className="btn go sm" onClick={video.start}>
                Start video
              </button>
            </div>
          </div>
        )}
      </div>

      <div className="video-footer">
        {!showIdle && !showStale && !showFailed && (
          <button type="button" className="btn white sm" onClick={video.start}>
            {startLabel}
          </button>
        )}

        {/* Enabled ONLY while video is live — a recording of a dead stream is a fabrication. */}
        <button
          type="button"
          className={recorder.recording ? 'btn stop sm' : 'btn white sm'}
          disabled={!recorder.recording && (!live || therapist === null)}
          onClick={onRecordPress}
        >
          {recorder.recording ? 'Stop & save recording' : 'Record'}
        </button>

        {recorder.recording && (
          <span className="tiny muted">Local file only · roughly 1–2 GB per hour</span>
        )}
        {recorder.savedNote !== null && !recorder.recording && (
          <span className="tiny muted">{recorder.savedNote}</span>
        )}
        {recorder.error !== null && (
          <span className="tiny" style={{ color: 'var(--red, #D93B30)' }}>
            {recorder.error}
          </span>
        )}

      </div>

      {confirming && (
        <Modal
          title="Record this session"
          description="The recording is saved to this computer only. It is never uploaded."
          onClose={() => setConfirming(false)}
          labelledBy="record-consent-title"
        >
          <p className="tiny" style={{ lineHeight: 1.7 }}>
            Recording the patient&rsquo;s session view requires the patient&rsquo;s explicit
            consent, given for this session. The file captures what this console received —
            stalls included — and stays on this machine.
          </p>
          <div className="cluster" style={{ marginTop: 14, justifyContent: 'flex-end' }}>
            <button type="button" className="btn quiet" onClick={() => setConfirming(false)}>
              Cancel
            </button>
            <button
              type="button"
              className="btn go"
              onClick={() => {
                setConsented(true)
                setConfirming(false)
                recorder.start()
              }}
            >
              Patient consent for recording obtained — start recording
            </button>
          </div>
        </Modal>
      )}
    </div>
  )
}

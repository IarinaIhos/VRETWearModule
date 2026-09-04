import { useEffect, useMemo, useState } from 'react'

/**
 * How many readings the live charts show at once.
 *
 * The pipeline samples at 1 Hz — the phone analyses on a 1,000 ms cadence and the publisher
 * throttles to one write a second — so this is the last minute. Two minutes spread each reading
 * across too few pixels to see it move; a minute gives every second visible width, which is
 * what makes the line appear to advance rather than jump.
 */
const LIVE_WINDOW_SAMPLES = 60

import {
  METRIC_LABELS,
  TRUST_LABELS,
  trustOf,
  type BiometricSample
} from '@domain/biometrics'
import { hasSessionClock, stageOf, STAGE_LABELS } from '@domain/controls'
import { inSessionOrder } from '@domain/note'

import { LineChart, type Series } from '../components/LineChart'
import { MetricTile } from '../components/MetricTile'
import { WaveformChart } from '../components/WaveformChart'
import { NoteComposer } from '../components/NoteComposer'
import { SessionActions, SessionFeedback } from '../components/SessionControls'
import { VrControls } from '../components/VrControls'
import { PatientView } from '../../video/PatientView'
import { formatClock, formatNumber, formatPercent } from '../format'
import { useAuthStore } from '../state/authStore'
import { useClinicStore } from '../state/clinicStore'
import { useLiveStore } from '../state/liveStore'
import { useNotesStore } from '../state/notesStore'

export function LiveSessionScreen({ sessionId }: { readonly sessionId: string }): JSX.Element {
  const patient = useClinicStore((state) => state.selectedPatient)
  const openSession = useClinicStore((state) => state.openSession)
  /*
   * What went wrong while setting the session up, which until now was written and never read.
   *
   * `startSession` reports here when it could not register the Realtime Database ownership
   * mirror — and that mirror is precisely what authorises a command write, so the therapist
   * would meet a refused calibration with no idea it had been predicted a moment earlier.
   */
  const setupError = useClinicStore((state) => state.error)
  const therapist = useAuthStore((state) => state.therapist)

  const watch = useLiveStore((state) => state.watch)
  const stopWatching = useLiveStore((state) => state.stopWatching)
  const snapshot = useLiveStore((state) => state.snapshot)
  const session = useLiveStore((state) => state.session)
  const trend = useLiveStore((state) => state.trend)
  const phoneCommands = useLiveStore((state) => state.phoneCommands)
  const alerts = useLiveStore((state) => state.alerts)
  const presence = useLiveStore((state) => state.presence)
  const commandError = useLiveStore((state) => state.commandError)
  const sendPhone = useLiveStore((state) => state.sendPhone)

  const sessionNotes = useNotesStore((state) => state.sessionNotes)
  const watchSession = useNotesStore((state) => state.watchSession)
  const stopWatchingSession = useNotesStore((state) => state.stopWatchingSession)
  const addSessionNote = useNotesStore((state) => state.addSessionNote)

  useEffect(() => {
    watch(sessionId)
    watchSession(sessionId)
    return () => {
      stopWatching()
      stopWatchingSession()
    }
  }, [sessionId, watch, stopWatching, watchSession, stopWatchingSession])

  const baseline = session?.baseline ?? null
  const stage = stageOf({
    status: session?.status ?? null,
    hasBaseline: baseline !== null,
    hasSummary: session?.summary != null
  })

  /*
   * A finished session opens its report by itself.
   *
   * Stopping is the end of the therapist's work at the instrument, and the next thing they want
   * is what was recorded — an interstitial screen with one button on it is a step that exists
   * only because someone had to write the navigation. The summary is written by the phone on
   * stop, so by the time the stage reads `finished` there is a report to show.
   */
  useEffect(() => {
    if (stage === 'finished') void openSession(sessionId)
  }, [stage, sessionId, openSession])

  const sensorError = snapshot.sensorError ?? presence?.sensorError ?? null
  const startedAtMs = session?.startedAtMs ?? null
  const elapsedMs = useElapsed(startedAtMs, stage === 'running')
  const showClock = hasSessionClock(stage) && startedAtMs !== null

  const isLive = stage === 'running' || stage === 'paused'

  /*
   * Which calibration phase the countdown belongs to. The phone publishes one `calibrating`
   * state for both, so the console tells them apart by the last calibration command it sent —
   * the guidance for the two captures is opposite (be still vs. move calmly), and showing
   * Phase A's "keep still" card during a movement capture instructs the therapist to ruin it.
   * With no command in the feed (a console joining mid-capture), resting is the safe default.
   */
  const lastCalibration = [...phoneCommands]
    .reverse()
    .find((c) => c.type === 'CALIBRATE' || c.type === 'CALIBRATE_MOVING')
  const isMovingCapture = lastCalibration?.type === 'CALIBRATE_MOVING'

  /*
   * A moving window, not the whole session.
   *
   * Live charts answer "what is happening now"; the whole recording belongs to the report. Left
   * to accumulate, the line compresses as the session runs — the same physiological change
   * looks dramatic in the first minute and invisible in the twentieth — and the axis keeps
   * shifting under a therapist trying to read it. A fixed window keeps the scale constant, so
   * movement means the same thing throughout.
   */
  const recent = useMemo(() => trend.slice(-LIVE_WINDOW_SAMPLES), [trend])
  const recentTimes = useMemo(
    () => recent.map((s) => (s.timestampMs - (startedAtMs ?? s.timestampMs)) / 1000),
    [recent, startedAtMs]
  )

  const actions =
    therapist === null ? null : (
      <SessionActions
        stage={stage}
        presence={presence}
        commands={phoneCommands}
        onSend={(type) => void sendPhone(type, therapist.id)}
      />
    )

  if (isLive) {
    return (
      <main className="session-ground">
        <header className="dashboard-header">
          <h2>Patient - {patient?.patientCode ?? 'P001'}</h2>
          <div className="cluster">
            {actions}
          </div>
          {showClock && (
            <h2 className="num">Session duration: {formatClock(elapsedMs)}</h2>
          )}
        </header>

        {sensorError !== null && (
          <div className="banner crit" style={{ marginBottom: 16 }}>
            <div>
              {/* Forwarded verbatim from the watch — some faults cannot be fixed remotely and
                  the system's job is to say precisely which. */}
              <strong>Sensor problem</strong>
              {sensorError}
            </div>
          </div>
        )}

        {commandError !== null && (
          <div className="banner crit" style={{ marginBottom: 16 }}>
            <div>
              <strong>{commandError}</strong>
            </div>
          </div>
        )}

        {/*
          * Says the estimate is being held, and never hides it.
          *
          * Blanking the anxiety value during movement would be the obvious alternative and is
          * the wrong one: a blank chart at the moment a patient is most active is
          * indistinguishable from a calm patient, and the therapist loses the thread exactly
          * when they need it. The value keeps showing; this says how much to trust it.
          */}
        <SignalTrustBanner sample={snapshot.sample} />

        {setupError !== null && (
          <div className="banner warn" style={{ marginBottom: 16 }}>
            <div>{setupError}</div>
          </div>
        )}

        <div className="dashboard-main">
          <aside className="sidebar">
            {/* Alerts first: it is the one panel that must be found without looking. */}
            <div className="dash-panel alert-box">
              <div className="card-head" style={{ marginBottom: 8 }}>
                <h3 style={{ margin: 0 }}>Alerts</h3>
                {alerts.length > 0 && <span className="tiny">{alerts.length}</span>}
              </div>
              {alerts.length === 0 ? (
                <p className="tiny">No threshold breaches.</p>
              ) : (
                <div className="alert-list">
                  {alerts.map((alert) => (
                    <div className="alert-row" key={`${alert.timestampMs}-${alert.metric}`}>
                      <div className="alert-text">
                        <strong className="tiny">
                          {METRIC_LABELS[alert.metric]} {alert.level.toLowerCase()}
                        </strong>
                        <span className="tiny">
                          {formatNumber(alert.value)} vs {formatNumber(alert.baseline)} ·{' '}
                          {formatClock(Math.max(0, alert.timestampMs - (startedAtMs ?? 0)))}
                        </span>
                      </div>
                      {/* Beside the alert, not beneath it — the breach and what to do about it
                          read as one line rather than two. */}
                      <div className="alert-actions">
                        <button
                          type="button"
                          className="btn stop sm"
                          onClick={() => therapist && void sendPhone('STOP', therapist.id)}
                        >
                          Stop
                        </button>
                        <button
                          type="button"
                          className="btn white sm"
                          onClick={() => therapist && void sendPhone('PAUSE', therapist.id)}
                        >
                          Pause
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>

            <div className="dash-panel compact">
              <VrControls sessionId={sessionId} />
            </div>

            {/* A small window in the rail, by the therapist's own choice: the metrics are what
                they monitor, and the video must never push a chart off screen. */}
            <PatientView sessionId={sessionId} />

            {/* Notes stay reachable during the session. Written the moment they are typed and
                stamped with the session clock, so a note lands beside the reading it
                describes. */}
            <div className="dash-panel notes-panel">
              <h3>Notes</h3>
              {therapist !== null && (
                <>
                  {/*
                    * One tap instead of typing, because SUDS ratings are taken mid-exposure
                    * with the therapist's eyes on the patient. Deliberately transcribed as an
                    * ordinary note ("suds: N") rather than a new record type: it lands in the
                    * same pipeline — stamped with the session clock, saved immediately,
                    * rendered in the report beside the charts — and every existing consumer
                    * keeps working.
                    */}
                  <SudsScale
                    onRate={(value) =>
                      addSessionNote(sessionId, `suds: ${value}`, showClock ? elapsedMs : null, {
                        id: therapist.id,
                        name: therapist.displayName || therapist.email
                      })
                    }
                  />
                  <NoteComposer
                    placeholder={`Note… stamped ${formatClock(elapsedMs)}`}
                    submitLabel="Add"
                    onSubmit={(text) =>
                      addSessionNote(sessionId, text, showClock ? elapsedMs : null, {
                        id: therapist.id,
                        name: therapist.displayName || therapist.email
                      })
                    }
                  />
                </>
              )}
              <div className="notes-list">
                {sessionNotes.length === 0 ? (
                  <p className="tiny muted">No notes yet.</p>
                ) : (
                  inSessionOrder(sessionNotes).map((note) => (
                    <div className="note" key={note.id}>
                      <span className="when">
                        {note.elapsedMs === null ? 'setup' : formatClock(note.elapsedMs)}
                      </span>
                      <span className="what">{note.text}</span>
                    </div>
                  ))
                )}
              </div>
            </div>
          </aside>

          <section className="main-content">
            <div className="dash-panel" style={{ minHeight: 120 }}>
              <h3>Calibration results</h3>
              {baseline !== null && (
                // The same tiles as everywhere else, so the resting figures a therapist
                // compares against read in the same form as the live values they compare.
                <div className="tiles" style={{ marginTop: 10 }}>
                  <MetricTile
                    label="RMSSD"
                    value={formatNumber(baseline.baselineRmssd)}
                    unit="ms"
                  />
                  <MetricTile
                    label="Mean RR"
                    value={formatNumber(baseline.baselineMeanRr)}
                    unit="ms"
                  />
                  <MetricTile
                    label="SDNN"
                    value={formatNumber(baseline.baselineSdnn)}
                    unit="ms"
                  />
                  <MetricTile
                    label="pNN50"
                    value={formatNumber(baseline.baselinePnn50, 2)}
                  />
                  <MetricTile
                    label="Resting HR"
                    value={String(baseline.baselineHr)}
                    unit="bpm"
                  />
                </div>
              )}
            </div>

            {/* Every reading against the baseline it is judged by — a raw RMSSD means nothing
                without this patient's resting figure beside it. Full width and first, because
                the current values are what a glance at the console is for. */}
            <div className="dash-panel" style={{ marginTop: 12 }}>
              {/* One white frame holding the whole row, styled like the grid's cards. The
                  class's 2x2 tile shape fitted the old card, so the columns are overridden. */}
              <div className="stat-card" style={{ minHeight: 0, justifyContent: 'center' }}>
                <div
                  className="now-grid"
                  style={{
                    gridTemplateColumns: 'repeat(5, minmax(0, 1fr))',
                    gridTemplateRows: 'none',
                    justifyItems: 'center',
                    textAlign: 'center'
                  }}
                >
                <MetricTile
                  label="Heart rate"
                  value={String(snapshot.sample?.hr ?? '—')}
                  unit="bpm"
                  metric="HEART_RATE"
                  reading={snapshot.sample?.hr}
                  baseline={baseline?.baselineHr}
                />
                <MetricTile
                  label="RMSSD"
                  value={
                    snapshot.sample === null ? '—' : formatNumber(snapshot.sample.rmssd)
                  }
                  unit="ms"
                  metric="RMSSD"
                  reading={snapshot.sample?.rmssd}
                  baseline={baseline?.baselineRmssd}
                />
                <MetricTile
                  label="Anxiety index"
                  value={
                    snapshot.sample === null
                      ? '—'
                      : formatNumber(snapshot.sample.anxietyIndex, 2)
                  }
                  footnote="0 calm · 1 peak"
                />
                <MetricTile
                  label="Signal quality"
                  value={
                    snapshot.sample === null
                      ? '—'
                      : formatPercent(snapshot.sample.signalQuality)
                  }
                  tone={
                    snapshot.sample !== null && !snapshot.sample.isReliable
                      ? 'flag'
                      : 'plain'
                  }
                  footnote={
                    snapshot.sample !== null && !snapshot.sample.isReliable
                      ? 'below threshold'
                      : undefined
                  }
                />
                {/* Beside signal quality on purpose: the two answer the same question from
                    opposite directions — was the light clean, and was the wrist still. A
                    window can pass one and fail the other. */}
                <MetricTile
                  label="Wrist motion"
                  value={
                    snapshot.sample?.motionLevel == null
                      ? '—'
                      : formatNumber(snapshot.sample.motionLevel, 3)
                  }
                  unit={snapshot.sample?.motionLevel == null ? undefined : 'g'}
                  tone={motionTone(snapshot.sample?.confidence)}
                  footnote={
                    snapshot.sample?.motionLevel == null
                      ? 'no motion data'
                      : `confidence ${formatPercent(snapshot.sample.confidence)}`
                  }
                />
                </div>
              </div>
            </div>

            {/* No heading: four labelled charts do not need a word telling you they are charts,
                and the row it occupied is height the charts can use. */}
            <div className="stats-container">
              <div className="stats-grid">
                <TrendCard
                  title="Heart rate"
                  unit="bpm"
                  colour="#1D4FD7"
                  values={recent.map((s) => s.hr)}
                  times={recentTimes}
                  baseline={baseline?.baselineHr ?? null}
                />
                <TrendCard
                  title="RMSSD"
                  unit="ms"
                  colour="#D93B30"
                  values={recent.map((s) => s.rmssd)}
                  times={recentTimes}
                  baseline={baseline?.baselineRmssd ?? null}
                />
                <TrendCard
                  title="Anxiety index"
                  unit=""
                  colour="#E07A2C"
                  values={recent.map((s) => s.anxietyIndex)}
                  times={recentTimes}
                  baseline={null}
                />
                {/* The raw trace, scrolled continuously on the animation clock rather than
                    stepped once per update — the one place the display is smoother than its
                    delivery. In the grid with the trends it derives from. */}
                <div className="stat-card">
                  <h3 style={{ fontSize: 13, marginBottom: 10 }}>PPG waveform</h3>
                  <WaveformChart waveform={snapshot.waveform} height={150} />
                </div>
              </div>
            </div>
          </section>
        </div>
      </main>
    )
  }

  /*
   * Setup and aftermath: explain, calibrate, review the baseline, or read the outcome.
   *
   * On cream rather than the session ground, because none of this is monitoring — and every
   * stage renders something. A stage that draws nothing leaves a therapist on a blank screen
   * with a dead button and no way to tell whether the app has failed or is simply waiting.
   */
  return (
    <main className="setup-ground">
      <div className="content wide stack">
        <header className="card-head" style={{ alignItems: 'center' }}>
          <div className="cluster">
            <h2>{patient?.patientCode ?? 'Session'}</h2>
            <span className={stage === 'calibration-abandoned' ? 'pill crit' : 'pill'}>
              {STAGE_LABELS[stage]}
            </span>
          </div>
          {actions}
        </header>

        {/* Says why a control is unavailable. Without it, a disabled button is indistinguishable
            from a broken one. */}
        <SessionFeedback presence={presence} commands={phoneCommands} error={commandError} />

        {/* Above the stage panel, because it explains why the button in the header may refuse. */}
        {setupError !== null && (
          <div className="banner warn">
            <div>{setupError}</div>
          </div>
        )}

        {sensorError !== null && stage !== 'finished' && (
          <div className="banner crit">
            <div>
              <strong>Sensor problem</strong>
              {sensorError}
            </div>
          </div>
        )}

        {stage === 'explain' && (
          <section className="card" style={{ maxWidth: 680 }}>
            <h3 style={{ marginBottom: 8 }}>Before you begin</h3>
            <p className="tiny" style={{ lineHeight: 1.7 }}>
              A session starts with a resting capture from {patient?.patientCode ?? 'the patient'}
              &rsquo;s watch. It takes about two minutes and produces the baseline every alert in
              the session is measured against — resting heart-rate variability differs enormously
              between people, so a fixed threshold would fire constantly for one patient and
              never for another.
            </p>
            <ol className="tiny muted" style={{ margin: '10px 0 0', paddingLeft: 18, lineHeight: 1.9 }}>
              <li>Watch worn snugly, high on the wrist, away from the wrist bone.</li>
              <li>Patient seated with their arm resting and still.</li>
              <li>No talking until the countdown finishes.</li>
              {/* Slow, deep breathing inflates RMSSD mechanically (respiratory sinus
                  arrhythmia) — a baseline captured that way biases every session reading
                  towards arousal, and no downstream processing can undo it. */}
              <li>
                Breathing naturally — settle the patient with quiet rest, not relaxation or
                breathing exercises.
              </li>
            </ol>
          </section>
        )}

        {stage === 'calibrating' && (
          <section className="calibrating">
            {/* The bar alone: it shows both that the capture is running and how far through it
                is, which a spinner beside it could only repeat less precisely. */}
            <Progress secondsRemaining={snapshot.calibrationSecondsRemaining} />
            <div>
              <div className="num countdown-value">
                {snapshot.calibrationSecondsRemaining ?? '—'}
                <span>s</span>
              </div>
              <div className="tiny muted">remaining</div>
            </div>
            <div className="card instructions">
              {isMovingCapture ? (
                <>
                  <h3 style={{ marginBottom: 8 }}>Keep the patient moving calmly</h3>
                  <p className="tiny muted" style={{ lineHeight: 1.7 }}>
                    Standing or walking slowly at an easy, steady pace, arms swinging
                    naturally, no talking, breathing naturally. This capture measures what
                    calm looks like for this patient while upright and moving; if it fails,
                    the seated baseline is kept unchanged.
                  </p>
                </>
              ) : (
                <>
                  <h3 style={{ marginBottom: 8 }}>Keep the patient still</h3>
                  <p className="tiny muted" style={{ lineHeight: 1.7 }}>
                    Arm resting on a surface, no talking, breathing naturally — no relaxation
                    or breathing exercises, which distort the reference. This capture becomes
                    the reference for every threshold in the session, so a restless one is
                    worth abandoning rather than accepting.
                  </p>
                </>
              )}
            </div>
          </section>
        )}

        {stage === 'calibration-abandoned' && (
          <section className="card" style={{ maxWidth: 680 }}>
            <h3 style={{ marginBottom: 8 }}>Calibration did not finish</h3>
            <p className="tiny" style={{ lineHeight: 1.7 }}>
              No baseline was recorded, so a session cannot start — every threshold is measured
              against one. Move the watch higher on the wrist, away from the wrist bone, make
              sure it is snug, and run it again.
            </p>
          </section>
        )}

        {stage === 'calibrated' && baseline !== null && (
          <section className="card">
            <div className="card-head">
              <h3>Baseline ready</h3>
              <span className="tiny muted">
                {baseline.beatCount} beats · {baseline.samplingHz} Hz
              </span>
            </div>
            <div className="tiles big baseline">
              <MetricTile label="RMSSD" value={formatNumber(baseline.baselineRmssd)} unit="ms" />
              <MetricTile label="Mean RR" value={formatNumber(baseline.baselineMeanRr)} unit="ms" />
              <MetricTile label="SDNN" value={formatNumber(baseline.baselineSdnn)} unit="ms" />
              <MetricTile label="pNN50" value={formatNumber(baseline.baselinePnn50, 2)} />
              <MetricTile label="Resting HR" value={String(baseline.baselineHr)} unit="bpm" />
            </div>
            {session?.movingBaseline != null ? (
              <p className="tiny muted" style={{ marginTop: 12 }}>
                Movement baseline recorded: RMSSD{' '}
                {formatNumber(session.movingBaseline.baselineRmssd)} ms ·{' '}
                {session.movingBaseline.baselineHr} bpm while walking calmly
                {session.movingArtefactPercent != null &&
                  ` — posture and movement alone shift RMSSD by ${formatNumber(
                    session.movingArtefactPercent
                  )}%`}
                . Readings taken while moving are judged against this, not the seated figures.
              </p>
            ) : (
              <p className="tiny muted" style={{ marginTop: 12 }}>
                These are what every alert in the session will be measured against. If they look
                unlike this patient&rsquo;s usual resting state, recalibrate before starting. For
                sessions where the patient will stand or walk, add the movement calibration so
                upright readings are not judged against a seated baseline.
              </p>
            )}
          </section>
        )}

        {stage === 'finished' && (
          <div className="banner info">
            <div style={{ flex: 1 }}>
              <strong>Session finished.</strong>
              The recording, its graphs and these notes are in the report.
            </div>
            <button type="button" className="btn" onClick={() => void openSession(sessionId)}>
              Open report
            </button>
          </div>
        )}

        {/* Notes stay reachable at every stage — including before a session starts, where they
            are stamped with wall-clock time because there is no session clock yet. */}
        <section className="card">
          <div className="card-head">
            <h3>Session notes</h3>
            <span className="tiny muted">Saved immediately · never held until stop</span>
          </div>
          {therapist !== null && stage !== 'finished' && (
            <NoteComposer
              placeholder="Note what you are seeing…"
              submitLabel="Add note"
              onSubmit={(text) =>
                addSessionNote(sessionId, text, showClock ? elapsedMs : null, {
                  id: therapist.id,
                  name: therapist.displayName || therapist.email
                })
              }
            />
          )}
          {sessionNotes.length === 0 ? (
            <p className="tiny muted" style={{ marginTop: 8 }}>
              No notes yet.
            </p>
          ) : (
            <div className="note-grid" style={{ marginTop: 8 }}>
              {inSessionOrder(sessionNotes).map((note) => (
                <div className="note" key={note.id}>
                  <span className="when">
                    {note.elapsedMs === null ? 'setup' : formatClock(note.elapsedMs)}
                  </span>
                  <span className="what">{note.text}</span>
                </div>
              ))}
            </div>
          )}
        </section>
      </div>
    </main>
  )
}

/**
 * Reports how much of the current reading was measured rather than carried over.
 *
 * Renders nothing while the wrist is still, which is most of a session — a permanent badge
 * saying "measured" would be noise, and would train the therapist to stop reading this area of
 * the screen precisely before the one time it matters.
 */
/**
 * The subjective-units-of-distress quick scale: five buttons, one tap, one note.
 *
 * Ratings are asked for aloud ("how anxious, one to five?") while the patient is inside the
 * scene, so the therapist has no hand free for a keyboard. Each press writes the note
 * "suds: N" through the ordinary notes path — the moment of the rating matters as much as
 * its value, and the session clock stamp is what lets the report lay subjective ratings
 * against the physiological trace.
 */
function SudsScale({ onRate }: { readonly onRate: (value: number) => void }): JSX.Element {
  return (
    <div className="cluster" style={{ gap: 4, alignItems: 'center', marginBottom: 8, flexWrap: 'wrap' }}>
      <span className="tiny muted" title="Subjective units of distress, rated by the patient">
        SUDS
      </span>
      {/* 1-10 since 2026-09-03; sessions before that date were rated 1-5 — do not compare
          raw values across the change. */}
      {[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((value) => (
        <button
          key={value}
          type="button"
          className="btn sm quiet"
          onClick={() => onRate(value)}
        >
          {value}
        </button>
      ))}
    </div>
  )
}

function SignalTrustBanner({
  sample
}: {
  readonly sample: BiometricSample | null
}): JSX.Element | null {
  if (sample === null || sample.motionLevel === null) return null

  const trust = trustOf(sample.confidence)
  if (trust === 'measured') return null

  return (
    <div className={trust === 'held' ? 'banner crit' : 'banner warn'} style={{ marginBottom: 16 }}>
      <div>
        <strong>{TRUST_LABELS[trust]}</strong>
        {trust === 'held'
          ? 'The wrist is moving too much to time individual beats. The anxiety value below is ' +
            'the last well-measured one, not a current reading.'
          : 'Beat-to-beat variability is partly obscured by movement. The estimate is leaning ' +
            'on heart rate, which tolerates motion better.'}
      </div>
      <span className="grow" />
      <span className="pill">{formatPercent(sample.confidence)} confidence</span>
    </div>
  )
}

/** Tone for the motion tile, driven by confidence rather than by a raw motion figure. */
function motionTone(confidence: number | undefined): 'plain' | 'flag' | 'alarm' {
  if (confidence === undefined) return 'plain'
  const trust = trustOf(confidence)
  if (trust === 'held') return 'alarm'
  if (trust === 'partial') return 'flag'
  return 'plain'
}

/**
 * How far through the capture we are.
 *
 * The total is learned rather than assumed: only the remaining seconds are published, and the
 * capture length differs by signal source — a PPG capture runs several times longer than the
 * ECG one it replaced. Remembering the highest value seen gives an honest denominator without
 * hard-coding a number that would quietly become wrong.
 */
function Progress({ secondsRemaining }: { readonly secondsRemaining: number | null }): JSX.Element {
  const [total, setTotal] = useState(0)
  useEffect(() => {
    if (secondsRemaining !== null && secondsRemaining > total) setTotal(secondsRemaining)
  }, [secondsRemaining, total])

  const percent =
    total > 0 && secondsRemaining !== null
      ? Math.min(100, ((total - secondsRemaining) / total) * 100)
      : 0

  return (
    <div
      className="progress"
      role="progressbar"
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={Math.round(percent)}
    >
      <div className="progress-fill" style={{ width: `${percent}%` }} />
    </div>
  )
}

function TrendCard({
  title,
  unit,
  colour,
  values,
  times,
  baseline
}: {
  readonly title: string
  readonly unit: string
  readonly colour: string
  readonly values: readonly number[]
  readonly times: readonly number[]
  readonly baseline: number | null
}): JSX.Element {
  const series = useMemo<Series[]>(() => {
    const lines: Series[] = [{ label: title, colour, values }]
    if (baseline !== null && values.length > 0) {
      lines.push({
        label: 'resting',
        colour: 'rgba(0,0,0,.1)',
        values: values.map(() => baseline)
      })
    }
    return lines
  }, [title, colour, values, baseline])

  const latest = values[values.length - 1]

  return (
    <div className="stat-card">
      <div className="chart-head" style={{ color: 'var(--ink-soft)' }}>
        <h3 style={{ fontSize: 14 }}>{title}</h3>
        {/* Named, not just shown: on a scrolling window the number at the top right could be
            read as the maximum or the average unless it says which it is. */}
        <span className="num">
          <span className="chart-current-label">current</span>{' '}
          {latest === undefined ? '—' : formatNumber(latest)} {unit}
        </span>
      </div>
      {/*
        Elapsed seconds, not wall clock. `xIsTime` treats the axis as epoch seconds and renders
        fragments of the time of day — ":46.520" — which tells a therapist nothing about how far
        into the session they are.
      */}
      <LineChart
        x={times}
        series={series}
        height={150}
        showLegend={false}
        showPoints
        formatX={(seconds) => formatClock(seconds * 1000)}
      />
    </div>
  )
}

function useElapsed(startedAtMs: number | null, running: boolean): number {
  const [now, setNow] = useState(() => Date.now())

  useEffect(() => {
    if (!running || startedAtMs === null) return
    setNow(Date.now())
    const id = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(id)
  }, [running, startedAtMs])

  return startedAtMs === null ? 0 : Math.max(0, now - startedAtMs)
}

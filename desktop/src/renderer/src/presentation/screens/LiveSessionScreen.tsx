import { useEffect, useMemo } from 'react'

import { ACTION_LABELS, METRIC_LABELS } from '@domain/biometrics'

import { CONTROL_COMMANDS } from '@domain/controls'

import { LineChart, type Series } from '../components/LineChart'
import { SessionControls } from '../components/SessionControls'
import { formatDateTime, formatNumber, formatPercent } from '../format'
import { useAuthStore } from '../state/authStore'
import { useClinicStore } from '../state/clinicStore'
import { useLiveStore } from '../state/liveStore'

/**
 * What the patient's body is doing, right now.
 *
 * Everything here comes from the Realtime Database rather than the clinical record: latency of
 * 50–200 ms is appropriate for a human reading a screen, and explicitly not suitable for
 * closed-loop control. The therapist is the control loop.
 */
export function LiveSessionScreen({ sessionId }: { readonly sessionId: string }): JSX.Element {
  const patient = useClinicStore((state) => state.selectedPatient)
  const back = useClinicStore((state) => state.back)

  const therapistId = useAuthStore((state) => state.therapist?.id)
  const watch = useLiveStore((state) => state.watch)
  const stopWatching = useLiveStore((state) => state.stopWatching)
  const snapshot = useLiveStore((state) => state.snapshot)
  const trend = useLiveStore((state) => state.trend)
  const connectedAtMs = useLiveStore((state) => state.connectedAtMs)
  const commands = useLiveStore((state) => state.commands)
  const presence = useLiveStore((state) => state.presence)
  const commandError = useLiveStore((state) => state.commandError)
  const send = useLiveStore((state) => state.send)

  useEffect(() => {
    if (therapistId === undefined) return
    watch(sessionId, therapistId)
    return stopWatching
  }, [sessionId, therapistId, watch, stopWatching])

  const waveformX = useMemo(
    () => (snapshot.waveform?.green ?? []).map((_, index) => index),
    [snapshot.waveform]
  )
  const waveformSeries = useMemo<Series[]>(
    () => [
      {
        label: 'PPG green',
        colour: '#4aa8ff',
        values: snapshot.waveform?.green ?? []
      }
    ],
    [snapshot.waveform]
  )

  const trendX = useMemo(() => trend.map((s) => s.timestampMs / 1000), [trend])
  const trendSeries = useMemo<Series[]>(
    () => [
      { label: 'Heart rate', colour: '#ff9f5a', values: trend.map((s) => s.hr) },
      { label: 'RMSSD', colour: '#6fd39a', values: trend.map((s) => s.rmssd) }
    ],
    [trend]
  )
  const anxietySeries = useMemo<Series[]>(
    () => [
      {
        label: 'Anxiety index',
        colour: '#ff6b6b',
        values: trend.map((s) => s.anxietyIndex)
      }
    ],
    [trend]
  )

  const { sample, waveform, lastAlert, status, watchState, sensorError } = snapshot

  return (
    <section className="panel">
      <header className="panel-head">
        <div>
          <button type="button" className="link" onClick={back}>
            ← {patient === null ? 'Patients' : patient.patientCode}
          </button>
          {/* The patient is named on the live view because a screen of physiological numbers
              with no identity attached is exactly the sort of thing that gets misattributed. */}
          <h2>{patient === null ? 'Live session' : `Live · ${patient.patientCode}`}</h2>
          <span className="muted small mono">{sessionId}</span>
        </div>
        <div className="row-side">
          <span className={`tag tag-${status ?? 'created'}`}>{status ?? 'waiting'}</span>
          <span className="muted small">watch: {watchState ?? 'unknown'}</span>
        </div>
      </header>

      <SessionControls
        status={status}
        presence={presence}
        commands={commands}
        error={commandError}
        onSend={(control) => {
          if (therapistId !== undefined) void send(CONTROL_COMMANDS[control], therapistId)
        }}
      />

      {snapshot.calibrationSecondsRemaining !== null &&
        snapshot.calibrationSecondsRemaining > 0 && (
          <p className="banner banner-elevated">
            Calibrating — {snapshot.calibrationSecondsRemaining}s remaining. The patient should
            stay still and quiet; this capture becomes the baseline every threshold in the
            session is measured against.
          </p>
        )}

      {sensorError !== null && (
        <p className="banner banner-danger">
          {/* Forwarded verbatim from the watch. Some faults cannot be fixed remotely, and the
              system's job is to say precisely which. */}
          Sensor problem: {sensorError}
        </p>
      )}

      {lastAlert !== null && lastAlert.level !== 'NONE' && (
        <div className={`banner banner-${lastAlert.level.toLowerCase()}`}>
          <strong>
            {METRIC_LABELS[lastAlert.metric]} {lastAlert.level}
          </strong>
          <span>
            {formatNumber(lastAlert.value)} against a baseline of{' '}
            {formatNumber(lastAlert.baseline)} · {formatDateTime(lastAlert.timestampMs)}
          </span>
          {lastAlert.suggestedActions.length > 0 && (
            <span className="muted small">
              Suggested: {lastAlert.suggestedActions.map((a) => ACTION_LABELS[a]).join(' · ')}
            </span>
          )}
        </div>
      )}

      {sample === null ? (
        <p className="muted">
          Connected, waiting for readings. Nothing is published until a session is running.
        </p>
      ) : (
        <div className="tiles">
          <Tile label="Heart rate" value={`${sample.hr}`} unit="bpm" />
          <Tile label="RMSSD" value={formatNumber(sample.rmssd)} unit="ms" />
          <Tile label="SDNN" value={formatNumber(sample.sdnn)} unit="ms" />
          <Tile label="Mean RR" value={formatNumber(sample.meanRr)} unit="ms" />
          <Tile label="Anxiety index" value={formatNumber(sample.anxietyIndex, 2)} />
          <Tile
            label="Signal quality"
            value={formatPercent(sample.signalQuality)}
            warn={!sample.isReliable}
          />
        </div>
      )}

      {sample !== null && !sample.isReliable && (
        <p className="muted small">
          This reading is below the reliability threshold — too few beats or poor sensor
          contact. The numbers above are shown, but should not be acted on.
        </p>
      )}

      <h3>PPG waveform</h3>
      {waveform === null ? (
        <p className="muted">No waveform yet.</p>
      ) : (
        <>
          <LineChart x={waveformX} series={waveformSeries} height={160} />
          <p className="muted small">
            {waveform.green.length} points at {waveform.samplingHz} Hz, refreshed once a second.
          </p>
        </>
      )}

      <h3>Trend since you connected</h3>
      {trend.length < 2 ? (
        <p className="muted">
          Collecting. The live channel is overwritten rather than appended, so it carries no
          history — this chart fills forward from{' '}
          {connectedAtMs === null ? 'now' : formatDateTime(connectedAtMs)}. The full recording is
          in the session report.
        </p>
      ) : (
        <>
          <LineChart x={trendX} series={trendSeries} height={180} xIsTime />
          <LineChart x={trendX} series={anxietySeries} height={140} xIsTime />
        </>
      )}
    </section>
  )
}

function Tile(props: {
  readonly label: string
  readonly value: string
  readonly unit?: string | undefined
  readonly warn?: boolean | undefined
}): JSX.Element {
  return (
    <div className={props.warn === true ? 'tile tile-warn' : 'tile'}>
      <span className="tile-label">{props.label}</span>
      <span className="tile-value">
        {props.value}
        {props.unit !== undefined && <span className="tile-unit"> {props.unit}</span>}
      </span>
    </div>
  )
}

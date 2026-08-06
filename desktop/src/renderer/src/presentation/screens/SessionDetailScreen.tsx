import { METRIC_LABELS } from '@domain/biometrics'

import {
  formatDateTime,
  formatDuration,
  formatNumber,
  formatPercent,
  formatSigned
} from '../format'
import { useClinicStore } from '../state/clinicStore'

/**
 * One session's record: baseline, summary, and what actually happened.
 *
 * Deliberately numeric for D4. The graphs this needs — one per signal, plus the computed values
 * over time — arrive in D7 once a charting layer exists; the samples are already loaded here,
 * so that phase is rendering rather than fetching.
 */
export function SessionDetailScreen(): JSX.Element {
  const report = useClinicStore((state) => state.report)
  const isLoading = useClinicStore((state) => state.isLoading)
  const error = useClinicStore((state) => state.error)
  const back = useClinicStore((state) => state.back)

  if (isLoading) return <p className="muted">Loading session…</p>
  if (error !== null) return <p className="error">{error}</p>
  if (report === null) return <p className="muted">No session loaded.</p>

  const { session, samples, alerts } = report
  const { baseline, summary } = session

  return (
    <section className="panel">
      <header className="panel-head">
        <div>
          <button type="button" className="link" onClick={back}>
            ← Sessions
          </button>
          <h2>{formatDateTime(session.startedAtMs ?? session.createdAtMs)}</h2>
        </div>
        <span className={`tag tag-${session.status}`}>{session.status}</span>
      </header>

      {summary !== null && (
        <div className="tiles">
          <Tile label="Duration" value={formatDuration(summary.durationMs)} />
          <Tile label="Readings" value={String(summary.sampleCount)} />
          <Tile
            label="Data coverage"
            value={formatPercent(summary.dataCoverage)}
            /* The figure to read before any other: it says how much of the session the
               conclusions actually rest on. */
            emphasis={summary.dataCoverage < 0.6 ? 'warn' : undefined}
          />
          <Tile label="Peak alert" value={summary.peakAlertLevel} />
          <Tile label="Alerts" value={String(summary.totalAlerts)} />
          <Tile
            label="Mean signal quality"
            value={formatPercent(summary.meanSignalQuality)}
          />
        </div>
      )}

      {summary === null && (
        <p className="muted">
          This session has no summary — it was never stopped cleanly, so only the readings
          written before it ended are available.
        </p>
      )}

      <h3>Baseline</h3>
      {baseline === null ? (
        <p className="muted">No baseline. Calibration did not complete for this session.</p>
      ) : (
        <dl className="facts">
          <dt>RMSSD</dt>
          <dd>{formatNumber(baseline.baselineRmssd)} ms</dd>
          <dt>Mean RR</dt>
          <dd>{formatNumber(baseline.baselineMeanRr)} ms</dd>
          <dt>SDNN</dt>
          <dd>{formatNumber(baseline.baselineSdnn)} ms</dd>
          <dt>pNN50</dt>
          <dd>{formatNumber(baseline.baselinePnn50)}</dd>
          <dt>Heart rate</dt>
          <dd>{baseline.baselineHr} bpm</dd>
          <dt>Beats detected</dt>
          <dd>{baseline.beatCount}</dd>
          <dt>Sampling rate</dt>
          <dd>{baseline.samplingHz} Hz</dd>
          <dt>Captured</dt>
          <dd>{formatDateTime(baseline.capturedAtMs)}</dd>
        </dl>
      )}

      {summary !== null && summary.metrics.length > 0 && (
        <>
          <h3>Metrics against baseline</h3>
          <table className="grid">
            <thead>
              <tr>
                <th>Metric</th>
                <th>Baseline</th>
                <th>Min</th>
                <th>Mean</th>
                <th>Max</th>
                <th>Worst deviation</th>
              </tr>
            </thead>
            <tbody>
              {summary.metrics.map((metric) => (
                <tr key={metric.metric}>
                  <td>{METRIC_LABELS[metric.metric]}</td>
                  <td>{formatNumber(metric.baseline)}</td>
                  <td>{formatNumber(metric.minimum)}</td>
                  <td>{formatNumber(metric.mean)}</td>
                  <td>{formatNumber(metric.maximum)}</td>
                  <td>{formatSigned(metric.worstDeviationPercent)}%</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}

      <h3>Alerts</h3>
      {alerts.length === 0 ? (
        <p className="muted">No threshold breaches were recorded.</p>
      ) : (
        <table className="grid">
          <thead>
            <tr>
              <th>Time</th>
              <th>Metric</th>
              <th>Level</th>
              <th>Value</th>
              <th>Baseline</th>
            </tr>
          </thead>
          <tbody>
            {alerts.map((alert) => (
              <tr key={`${alert.timestampMs}-${alert.metric}`}>
                <td>{formatDateTime(alert.timestampMs)}</td>
                <td>{METRIC_LABELS[alert.metric]}</td>
                <td>
                  <span className={`tag tag-${alert.level.toLowerCase()}`}>{alert.level}</span>
                </td>
                <td>{formatNumber(alert.value)}</td>
                <td>{formatNumber(alert.baseline)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <p className="muted small">
        {samples.length} readings loaded from {Math.ceil(samples.length / 30)} chunks. Graphs
        arrive in D7.
      </p>
    </section>
  )
}

function Tile(props: {
  readonly label: string
  readonly value: string
  // Explicitly `| undefined` because exactOptionalPropertyTypes distinguishes "absent" from
  // "present and undefined", and the caller passes the latter.
  readonly emphasis?: 'warn' | undefined
}): JSX.Element {
  return (
    <div className={props.emphasis === 'warn' ? 'tile tile-warn' : 'tile'}>
      <span className="tile-label">{props.label}</span>
      <span className="tile-value">{props.value}</span>
    </div>
  )
}

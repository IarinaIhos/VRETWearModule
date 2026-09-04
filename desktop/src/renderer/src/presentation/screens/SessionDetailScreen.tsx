import { useCallback, useEffect, useMemo, useRef, useState, type WheelEvent } from 'react'

import { METRIC_LABELS, type BiometricSample } from '@domain/biometrics'
import { inSessionOrder } from '@domain/note'

import { LineChart, type Band, type Series } from '../components/LineChart'
import { MetricTile } from '../components/MetricTile'
import { NoteComposer } from '../components/NoteComposer'
import {
  formatClock,
  formatDateTime,
  formatDuration,
  formatNumber,
  formatPercent,
  formatSigned
} from '../format'
import {
  buildSessionReportHtml,
  downloadSessionReport,
  reportFilename
} from '../export/sessionReportHtml'
import { useAuthStore } from '../state/authStore'
import { useClinicStore } from '../state/clinicStore'
import { useNotesStore } from '../state/notesStore'

/** Alert windows are shaded this wide either side, so a single breach is still visible. */
const ALERT_WINDOW_MS = 15_000

/**
 * The session report.
 *
 * A graph per signal, on one shared clock, with the alert windows shaded across all of them —
 * so a therapist can see what else was happening when a breach fired rather than reading each
 * chart in isolation. Signal quality is charted alongside the clinical signals deliberately: it
 * is the honesty check on everything above it, and burying it would let a poor recording read
 * as a confident result.
 */
export function SessionDetailScreen(): JSX.Element {
  const report = useClinicStore((state) => state.report)
  const patient = useClinicStore((state) => state.selectedPatient)
  const isLoading = useClinicStore((state) => state.isLoading)
  const error = useClinicStore((state) => state.error)

  const therapist = useAuthStore((state) => state.therapist)
  const sessionNotes = useNotesStore((state) => state.sessionNotes)
  const watchSession = useNotesStore((state) => state.watchSession)
  const stopWatchingSession = useNotesStore((state) => state.stopWatchingSession)
  const addSessionNote = useNotesStore((state) => state.addSessionNote)

  const sessionId = report?.session.id
  useEffect(() => {
    if (sessionId === undefined) return
    watchSession(sessionId)
    return stopWatchingSession
  }, [sessionId, watchSession, stopWatchingSession])

  const samples = report?.samples ?? []
  const alerts = report?.alerts ?? []

  /*
   * The x axis is elapsed seconds, not wall clock.
   *
   * A report is read as "what happened during the session", and notes are stamped the same way,
   * so both land on the same scale without the reader converting timestamps in their head.
   */
  const origin = samples[0]?.timestampMs ?? 0
  const x = useMemo(
    () => samples.map((s) => (s.timestampMs - origin) / 1000),
    [samples, origin]
  )

  const alertBands = useMemo<Band[]>(
    () =>
      alerts.map((alert) => ({
        from: (alert.timestampMs - origin - ALERT_WINDOW_MS / 2) / 1000,
        to: (alert.timestampMs - origin + ALERT_WINDOW_MS / 2) / 1000,
        colour:
          alert.level === 'HIGH' ? 'rgba(217, 59, 48, 0.16)' : 'rgba(224, 122, 44, 0.16)'
      })),
    [alerts, origin]
  )

  // Stretches the phone judged unreliable, shaded on the quality chart so an excluded run of
  // readings is visible rather than implied by a dip.
  const unreliableBands = useMemo<Band[]>(
    () => unreliableRuns(samples, origin),
    [samples, origin]
  )

  if (isLoading) return <p className="muted tiny">Loading session…</p>
  if (error !== null) {
    return (
      <div className="banner crit">
        <div>
          <strong>{error}</strong>
        </div>
      </div>
    )
  }
  if (report === null) return <p className="muted tiny">No session loaded.</p>

  const { session } = report
  const { summary, baseline } = session

  const author =
    therapist === null
      ? null
      : { id: therapist.id, name: therapist.displayName || therapist.email }

  return (
    <section className="stack">
      <div className="card-head">
        <div>
          <h2>{formatDateTime(session.startedAtMs ?? session.createdAtMs)}</h2>
          <span className="tiny muted">
            {session.device === null
              ? 'Device not recorded'
              : `${session.device.watchModel} · ${session.device.phoneModel} · v${session.device.appVersion}`}
          </span>
        </div>
        <div className="cluster">
          <span className={session.status === 'aborted' ? 'pill crit' : 'pill'}>
            {session.status === 'stopped' ? 'stopped normally' : session.status}
          </span>
          {/*
            Built entirely from what this screen already loaded — the download is a rendering
            of the report in hand, never a second fetch that could disagree with it.
          */}
          <button
            type="button"
            className="btn sm"
            onClick={() => {
              const code = patient?.patientCode ?? 'patient'
              const html = buildSessionReportHtml(
                report,
                sessionNotes,
                code,
                therapist === null ? 'therapist' : therapist.displayName || therapist.email
              )
              downloadSessionReport(
                html,
                reportFilename(code, session.startedAtMs ?? session.createdAtMs)
              )
            }}
          >
            Download report
          </button>
        </div>
      </div>

      {summary === null ? (
        <div className="banner warn">
          <div>
            <strong>This session has no summary.</strong>
            It never stopped cleanly, so only the readings written before it ended are
            available — {samples.length} of them.
          </div>
        </div>
      ) : (
        <div className="tiles">
          <MetricTile label="Duration" value={formatDuration(summary.durationMs)} />
          <MetricTile label="Readings" value={String(summary.sampleCount)} />
          <MetricTile
            label="Data coverage"
            value={formatPercent(summary.dataCoverage)}
            /* Read before anything else: it says how much of the session the conclusions
               below actually rest on. */
            tone={summary.dataCoverage < 0.6 ? 'flag' : 'plain'}
          />
          <MetricTile
            label="Peak alert"
            value={summary.peakAlertLevel}
            tone={summary.peakAlertLevel === 'HIGH' ? 'alarm' : 'plain'}
          />
          <MetricTile label="Alerts" value={String(summary.totalAlerts)} />
          <MetricTile
            label="Mean quality"
            value={formatPercent(summary.meanSignalQuality)}
          />
        </div>
      )}

      {samples.length === 0 ? (
        <p className="muted tiny">No readings were recorded for this session.</p>
      ) : (
        <div className="pair">
          <ReportChart
            title="Heart rate"
            unit="bpm"
            colour="#1D4FD7"
            x={x}
            values={samples.map((s) => s.hr)}
            baseline={baseline?.baselineHr ?? null}
            bands={alertBands}
          />
          <ReportChart
            title="RMSSD"
            unit="ms"
            colour="#1D4FD7"
            x={x}
            values={samples.map((s) => s.rmssd)}
            baseline={baseline?.baselineRmssd ?? null}
            bands={alertBands}
          />
          <ReportChart
            title="Anxiety index"
            unit=""
            colour="#E07A2C"
            x={x}
            values={samples.map((s) => s.anxietyIndex)}
            baseline={null}
            bands={alertBands}
          />
          <ReportChart
            title="Signal quality"
            unit=""
            colour="#1E8E60"
            x={x}
            values={samples.map((s) => s.signalQuality)}
            baseline={null}
            bands={unreliableBands}
            footnote="Shaded spans were judged unreliable and excluded from the alert logic."
          />
        </div>
      )}

      {summary !== null && summary.metrics.length > 0 && (
        <div className="card scroll-x">
          <h3 style={{ marginBottom: 10 }}>Metrics against baseline</h3>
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
                  <td className="num">{formatNumber(metric.baseline)}</td>
                  <td className="num">{formatNumber(metric.minimum)}</td>
                  <td className="num">{formatNumber(metric.mean)}</td>
                  <td className="num">{formatNumber(metric.maximum)}</td>
                  <td className="num">{formatSigned(metric.worstDeviationPercent)}%</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <div className="card">
        <div className="card-head">
          <h3>Alerts</h3>
          <span className="tiny muted">{alerts.length} recorded</span>
        </div>
        {alerts.length === 0 ? (
          <p className="tiny muted">
            No threshold breaches. For a calm session that is the correct result, not a gap.
          </p>
        ) : (
          <div className="scroll-x">
            <table className="grid">
              <thead>
                <tr>
                  <th>At</th>
                  <th>Metric</th>
                  <th>Level</th>
                  <th>Value</th>
                  <th>Baseline</th>
                </tr>
              </thead>
              <tbody>
                {alerts.map((alert) => (
                  <tr key={`${alert.timestampMs}-${alert.metric}`}>
                    <td className="num">{formatClock(alert.timestampMs - origin)}</td>
                    <td>{METRIC_LABELS[alert.metric]}</td>
                    <td>
                      <span className={alert.level === 'HIGH' ? 'pill crit' : 'pill warn'}>
                        {alert.level.toLowerCase()}
                      </span>
                    </td>
                    <td className="num">{formatNumber(alert.value)}</td>
                    <td className="num">{formatNumber(alert.baseline)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>

      <div className="card">
        <div className="card-head">
          <h3>Notes taken during this session</h3>
          <span className="tiny muted">
            {sessionNotes.length === 0 ? 'none' : `${sessionNotes.length} written live`}
          </span>
        </div>

        {sessionNotes.length === 0 ? (
          <p className="tiny muted">No notes were written during this session.</p>
        ) : (
          <div className="note-grid">
            {inSessionOrder(sessionNotes).map((note) => (
              <div className="note" key={note.id}>
                <span className="when">
                  {note.elapsedMs === null ? 'after' : formatClock(note.elapsedMs)}
                </span>
                <span>
                  <span className="what">{note.text}</span>
                  <span className="who">{note.authorName}</span>
                </span>
              </div>
            ))}
          </div>
        )}

        {author !== null && sessionId !== undefined && (
          <div style={{ borderTop: '1px solid var(--line)', marginTop: 12, paddingTop: 12 }}>
            <div className="tiny muted" style={{ marginBottom: 6 }}>
              {/* Written from memory, deliberately — this is the place for a judgement about
                  the session as a whole rather than a moment in it. */}
              Closing note — added after the session
            </div>
            <NoteComposer
              placeholder="Summarise how the session went…"
              submitLabel="Save"
              onSubmit={(text) => addSessionNote(sessionId, text, null, author)}
            />
          </div>
        )}
      </div>
    </section>
  )
}

function ReportChart({
  title,
  unit,
  colour,
  x,
  values,
  baseline,
  bands,
  footnote
}: {
  readonly title: string
  readonly unit: string
  readonly colour: string
  readonly x: readonly number[]
  readonly values: readonly number[]
  readonly baseline: number | null
  readonly bands: readonly Band[]
  readonly footnote?: string
}): JSX.Element {
  const series = useMemo<Series[]>(() => {
    const lines: Series[] = [{ label: title, colour, values }]
    // The resting value drawn straight across, so the distance from it is readable at a glance
    // rather than something to calculate.
    if (baseline !== null && values.length > 0) {
      lines.push({
        label: 'resting',
        colour: 'rgba(16,39,94,.22)',
        values: values.map(() => baseline)
      })
    }
    return lines
  }, [title, colour, values, baseline])

  const finite = values.filter((v) => Number.isFinite(v))
  const min = finite.length === 0 ? 0 : Math.min(...finite)
  const max = finite.length === 0 ? 0 : Math.max(...finite)

  // Roughly four pixels per reading — enough for a one-second sample to be distinguishable —
  // with a floor so a short session still fills its card rather than sitting in a corner.
  const chartWidth = Math.max(560, values.length * 4)

  const track = useRef<HTMLDivElement>(null)
  const [visible, setVisible] = useState(1)
  const [offset, setOffset] = useState(0)

  const measure = useCallback(() => {
    const element = track.current
    if (element === null || element.scrollWidth === 0) return
    setVisible(Math.min(1, element.clientWidth / element.scrollWidth))
    setOffset(element.scrollLeft / element.scrollWidth)
  }, [])

  useEffect(measure, [measure, chartWidth])

  const onScroll = measure

  /*
   * The wheel scrolls this chart sideways.
   *
   * With the scrollbar hidden there is no other obvious way to move through a recording with a
   * mouse — shift-scroll is not something a clinician should have to know. Vertical intent is
   * left alone so the page still scrolls when the pointer is over a chart that has nowhere left
   * to go.
   */
  const onWheel = useCallback((event: WheelEvent<HTMLDivElement>) => {
    const element = event.currentTarget
    const atStart = element.scrollLeft <= 0
    const atEnd = element.scrollLeft + element.clientWidth >= element.scrollWidth - 1
    const goingForward = event.deltaY > 0
    if ((goingForward && atEnd) || (!goingForward && atStart)) return

    event.preventDefault()
    element.scrollLeft += event.deltaY
  }, [])

  return (
    <div className="card">
      <div className="chart-head">
        <h3>{title}</h3>
        <span>
          min {formatNumber(min)} · max {formatNumber(max)} {unit}
        </span>
      </div>
      {/*
        Drawn at its natural width and scrolled, rather than fitted to the panel. A twenty
        minute session is over a thousand readings; squeezed into a card they become a solid
        smear, and the shape of what happened — the thing the chart exists to show — is lost.
      */}
      <div
        className="chart-scroll"
        ref={track}
        onScroll={onScroll}
        onWheel={onWheel}
        role="region"
        aria-label={`${title} over the session, scrollable`}
        tabIndex={0}
      >
        <LineChart
          x={x}
          series={series}
          height={168}
          bands={bands}
          width={chartWidth}
          showLegend={false}
          xLabel="Elapsed"
          yLabel={unit === '' ? title : unit}
          // The axis is in seconds; formatClock reads milliseconds.
          formatX={(seconds) => formatClock(seconds * 1000)}
        />
      </div>
      <div className="chart-progress" aria-hidden="true">
        <span style={{ width: `${visible * 100}%`, marginLeft: `${offset * 100}%` }} />
      </div>
      {footnote !== undefined && (
        <p className="tiny muted" style={{ marginTop: 6 }}>
          {footnote}
        </p>
      )}
    </div>
  )
}

/**
 * Contiguous stretches the phone judged unreliable.
 *
 * Grouped into runs rather than shaded per reading: one band over a ten-second dropout reads as
 * a dropout, where forty separate slivers read as noise in the chart itself.
 */
function unreliableRuns(
  samples: readonly BiometricSample[],
  origin: number
): Band[] {
  const bands: Band[] = []
  let start: number | null = null

  samples.forEach((sample, index) => {
    const bad = !sample.isReliable
    if (bad && start === null) start = sample.timestampMs
    const last = index === samples.length - 1
    if ((!bad || last) && start !== null) {
      bands.push({
        from: (start - origin) / 1000,
        to: (sample.timestampMs - origin) / 1000,
        colour: 'rgba(224, 122, 44, 0.16)'
      })
      start = null
    }
  })

  return bands
}

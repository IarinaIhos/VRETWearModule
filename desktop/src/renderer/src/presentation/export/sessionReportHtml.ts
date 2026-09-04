import { METRIC_LABELS, type Alert, type BiometricSample } from '@domain/biometrics'
import { inSessionOrder, type SessionNote } from '@domain/note'
import type { SessionReport } from '@domain/session'

import {
  formatClock,
  formatDateTime,
  formatDuration,
  formatNumber,
  formatPercent,
  formatSigned
} from '../format'

/**
 * The session report as a single, self-contained HTML file.
 *
 * A file rather than a print of the screen, because the report leaves the console: it gets
 * attached to a clinical record, mailed to a supervisor, archived. Self-contained means it
 * must still open in ten years on a machine that has never heard of this application — so
 * everything is inline (styles, SVG charts, even the raw readings as a CSV appendix) and
 * nothing references the network.
 *
 * The full sample series rides along in a collapsed appendix deliberately: a report that
 * carries its own data can be re-analysed later without the database, which is exactly what a
 * study or an audit will want.
 */
export function buildSessionReportHtml(
  report: SessionReport,
  notes: readonly SessionNote[],
  patientCode: string,
  generatedBy: string
): string {
  const { session, samples, alerts } = report
  const { summary, baseline, movingBaseline, movingArtefactPercent } = session
  const origin = samples[0]?.timestampMs ?? 0
  const startedAt = session.startedAtMs ?? session.createdAtMs

  const chartRows =
    samples.length === 0
      ? '<p class="muted">No readings were recorded for this session.</p>'
      : [
          chart('Heart rate (bpm)', samples, (s) => s.hr, origin, alerts, {
            baseline: baseline?.baselineHr ?? null,
            colour: '#1D4FD7'
          }),
          chart('RMSSD (ms)', samples, (s) => s.rmssd, origin, alerts, {
            baseline: baseline?.baselineRmssd ?? null,
            colour: '#1D4FD7'
          }),
          chart('Anxiety index', samples, (s) => s.anxietyIndex, origin, alerts, {
            baseline: null,
            colour: '#E07A2C'
          }),
          chart('Signal quality', samples, (s) => s.signalQuality, origin, alerts, {
            baseline: null,
            colour: '#1E8E60'
          })
        ].join('\n')

  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Session report — ${esc(patientCode)} — ${esc(formatDateTime(startedAt))}</title>
<style>
  body { font: 14px/1.5 -apple-system, "Segoe UI", Roboto, sans-serif; color: #1a2233;
         max-width: 920px; margin: 0 auto; padding: 32px 20px; background: #fff; }
  h1 { font-size: 20px; margin: 0; } h2 { font-size: 15px; margin: 26px 0 8px; }
  .muted { color: #6b7385; } .tiny { font-size: 12px; }
  .head { display: flex; justify-content: space-between; align-items: baseline;
          border-bottom: 2px solid #1a2233; padding-bottom: 10px; }
  .tiles { display: grid; grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
           gap: 8px; margin: 14px 0; }
  .tile { border: 1px solid #dfe3ec; border-radius: 6px; padding: 8px 10px; }
  .tile b { display: block; font-size: 16px; }
  .tile span { font-size: 11px; color: #6b7385; text-transform: uppercase; }
  table { border-collapse: collapse; width: 100%; font-size: 13px; }
  th, td { text-align: left; padding: 5px 8px; border-bottom: 1px solid #e8ebf2; }
  th { font-size: 11px; text-transform: uppercase; color: #6b7385; }
  td.num { font-variant-numeric: tabular-nums; }
  .pill { font-size: 11px; padding: 1px 8px; border-radius: 999px; background: #eef1f7; }
  .pill.crit { background: #fbe4e2; color: #b3261e; }
  .pill.warn { background: #fdf0e3; color: #a05a1c; }
  figure { margin: 14px 0; } figcaption { font-size: 12px; color: #6b7385; margin-bottom: 4px; }
  svg { width: 100%; height: auto; border: 1px solid #e8ebf2; border-radius: 6px; }
  .note { margin: 6px 0; } .note .when { font-variant-numeric: tabular-nums; color: #6b7385;
          margin-right: 8px; }
  details { margin-top: 18px; } pre { font-size: 11px; overflow-x: auto; background: #f6f7fa;
          padding: 10px; border-radius: 6px; }
  footer { margin-top: 30px; border-top: 1px solid #e8ebf2; padding-top: 8px;
           font-size: 11px; color: #6b7385; }
  @media print { details { display: none; } body { padding: 0; } }
</style>
</head>
<body>
<div class="head">
  <div>
    <h1>Exposure session — ${esc(patientCode)}</h1>
    <span class="tiny muted">${esc(formatDateTime(startedAt))}
      ${session.device === null ? '' : esc(` · ${session.device.watchModel} · ${session.device.phoneModel} · v${session.device.appVersion}`)}
    </span>
  </div>
  <span class="pill${session.status === 'aborted' ? ' crit' : ''}">${esc(
    session.status === 'stopped' ? 'stopped normally' : session.status
  )}</span>
</div>

${
  summary === null
    ? `<p class="muted">This session has no summary — it never stopped cleanly. Only the ${samples.length} readings written before it ended are shown.</p>`
    : `<div class="tiles">
  ${tile('Duration', formatDuration(summary.durationMs))}
  ${tile('Readings', String(summary.sampleCount))}
  ${tile('Data coverage', formatPercent(summary.dataCoverage))}
  ${tile('Peak alert', summary.peakAlertLevel)}
  ${tile('Alerts', String(summary.totalAlerts))}
  ${tile('Mean quality', formatPercent(summary.meanSignalQuality))}
</div>`
}

<h2>Baselines</h2>
${
  baseline === null
    ? '<p class="muted">No baseline was recorded.</p>'
    : `<table><thead><tr><th></th><th>HR</th><th>RMSSD</th><th>SDNN</th><th>pNN50</th></tr></thead><tbody>
<tr><td>Seated resting</td><td class="num">${baseline.baselineHr} bpm</td>
<td class="num">${formatNumber(baseline.baselineRmssd)} ms</td>
<td class="num">${formatNumber(baseline.baselineSdnn)} ms</td>
<td class="num">${formatNumber(baseline.baselinePnn50)}%</td></tr>
${
  movingBaseline === null
    ? ''
    : `<tr><td>Walking calmly</td><td class="num">${movingBaseline.baselineHr} bpm</td>
<td class="num">${formatNumber(movingBaseline.baselineRmssd)} ms</td>
<td class="num">${formatNumber(movingBaseline.baselineSdnn)} ms</td>
<td class="num">${formatNumber(movingBaseline.baselinePnn50)}%</td></tr>`
}
</tbody></table>
${
  movingArtefactPercent === null
    ? ''
    : `<p class="tiny muted">Posture and movement alone shift RMSSD by ${esc(formatNumber(movingArtefactPercent))}% for this patient — a per-patient finding, not a correction applied to readings.</p>`
}`
}

<h2>Signals over the session</h2>
<p class="tiny muted">Shaded spans mark alert windows. Dashed line: the seated baseline.</p>
${chartRows}

${
  summary !== null && summary.metrics.length > 0
    ? `<h2>Metrics against baseline</h2>
<table><thead><tr><th>Metric</th><th>Baseline</th><th>Min</th><th>Mean</th><th>Max</th><th>Worst deviation</th></tr></thead><tbody>
${summary.metrics
  .map(
    (m) => `<tr><td>${esc(METRIC_LABELS[m.metric])}</td><td class="num">${formatNumber(m.baseline)}</td>
<td class="num">${formatNumber(m.minimum)}</td><td class="num">${formatNumber(m.mean)}</td>
<td class="num">${formatNumber(m.maximum)}</td><td class="num">${formatSigned(m.worstDeviationPercent)}%</td></tr>`
  )
  .join('\n')}
</tbody></table>`
    : ''
}

<h2>Alerts — ${alerts.length} recorded</h2>
${
  alerts.length === 0
    ? '<p class="muted">No threshold breaches. For a calm session that is the correct result, not a gap.</p>'
    : `<table><thead><tr><th>At</th><th>Metric</th><th>Level</th><th>Value</th><th>Baseline</th><th></th></tr></thead><tbody>
${alerts
  .map(
    (a) => `<tr><td class="num">${formatClock(a.timestampMs - origin)}</td>
<td>${esc(METRIC_LABELS[a.metric])}</td>
<td><span class="pill${a.level === 'HIGH' ? ' crit' : ' warn'}">${esc(a.level.toLowerCase())}</span></td>
<td class="num">${formatNumber(a.value)}</td><td class="num">${formatNumber(a.baseline)}</td>
<td class="tiny muted">${a.held ? 'held through low confidence' : ''}</td></tr>`
  )
  .join('\n')}
</tbody></table>`
}

<h2>Notes</h2>
${
  notes.length === 0
    ? '<p class="muted">No notes were written for this session.</p>'
    : inSessionOrder(notes)
        .map(
          (n) => `<div class="note"><span class="when">${
            n.elapsedMs === null ? 'after' : formatClock(n.elapsedMs)
          }</span>${esc(n.text)} <span class="tiny muted">— ${esc(n.authorName)}</span></div>`
        )
        .join('\n')
}

<details>
  <summary class="tiny">Raw readings (CSV, ${samples.length} rows) — for re-analysis</summary>
  <pre>${esc(samplesCsv(samples, origin))}</pre>
</details>

<footer>Generated ${esc(formatDateTime(Date.now()))} by ${esc(generatedBy)} · VRET therapist console · session ${esc(session.id)}</footer>
</body>
</html>`
}

/** Hands the built report to the browser as a file download. */
export function downloadSessionReport(html: string, filename: string): void {
  const blob = new Blob([html], { type: 'text/html;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.click()
  // Revoked on a delay: revoking synchronously races the download start in Chromium.
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

export function reportFilename(patientCode: string, startedAtMs: number): string {
  const d = new Date(startedAtMs)
  const pad = (n: number): string => String(n).padStart(2, '0')
  const stamp = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}_${pad(d.getHours())}-${pad(d.getMinutes())}`
  const code = patientCode.replace(/[^A-Za-z0-9_-]/g, '') || 'patient'
  return `session-report_${code}_${stamp}.html`
}

// ---------------------------------------------------------------------------

function tile(label: string, value: string): string {
  return `<div class="tile"><span>${esc(label)}</span><b>${esc(value)}</b></div>`
}

/**
 * One signal as an inline SVG: polyline over elapsed time, alert windows shaded, baseline
 * dashed. Static SVG rather than a canvas or script so the file renders anywhere, prints
 * cleanly, and contains no executable code.
 */
function chart(
  title: string,
  samples: readonly BiometricSample[],
  pick: (s: BiometricSample) => number,
  origin: number,
  alerts: readonly Alert[],
  options: { baseline: number | null; colour: string }
): string {
  const width = 880
  const height = 150
  const pad = { left: 46, right: 8, top: 8, bottom: 18 }

  const xs = samples.map((s) => (s.timestampMs - origin) / 1000)
  const values = samples.map(pick)
  const finite = values.filter((v) => Number.isFinite(v))
  if (finite.length === 0) return ''

  const spanX = Math.max(xs[xs.length - 1] ?? 1, 1)
  let lo = Math.min(...finite, options.baseline ?? Infinity)
  let hi = Math.max(...finite, options.baseline ?? -Infinity)
  if (hi - lo < 1e-9) {
    lo -= 1
    hi += 1
  }
  const px = (x: number): number => pad.left + (x / spanX) * (width - pad.left - pad.right)
  const py = (v: number): number =>
    pad.top + (1 - (v - lo) / (hi - lo)) * (height - pad.top - pad.bottom)

  const bands = alerts
    .map((a) => {
      const from = px(Math.max((a.timestampMs - origin - 7_500) / 1000, 0))
      const to = px(Math.min((a.timestampMs - origin + 7_500) / 1000, spanX))
      const fill = a.level === 'HIGH' ? 'rgba(217,59,48,.14)' : 'rgba(224,122,44,.14)'
      return `<rect x="${from.toFixed(1)}" y="${pad.top}" width="${(to - from).toFixed(1)}" height="${height - pad.top - pad.bottom}" fill="${fill}"/>`
    })
    .join('')

  const points = values
    .map((value, i) => {
      const x = xs[i]
      return x !== undefined && Number.isFinite(value)
        ? `${px(x).toFixed(1)},${py(value).toFixed(1)}`
        : null
    })
    .filter((p): p is string => p !== null)
    .join(' ')

  const baselineLine =
    options.baseline === null
      ? ''
      : `<line x1="${pad.left}" y1="${py(options.baseline).toFixed(1)}" x2="${width - pad.right}" y2="${py(options.baseline).toFixed(1)}" stroke="rgba(16,39,94,.35)" stroke-dasharray="4 4"/>`

  const clockEnd = formatClock(spanX * 1000)
  return `<figure>
<figcaption>${esc(title)} — min ${formatNumber(lo)} · max ${formatNumber(hi)}</figcaption>
<svg viewBox="0 0 ${width} ${height}" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="${esc(title)}">
${bands}${baselineLine}
<polyline points="${points}" fill="none" stroke="${options.colour}" stroke-width="1.5"/>
<text x="${pad.left - 6}" y="${py(hi) + 4}" text-anchor="end" font-size="10" fill="#6b7385">${formatNumber(hi)}</text>
<text x="${pad.left - 6}" y="${py(lo) + 4}" text-anchor="end" font-size="10" fill="#6b7385">${formatNumber(lo)}</text>
<text x="${pad.left}" y="${height - 4}" font-size="10" fill="#6b7385">0:00</text>
<text x="${width - pad.right}" y="${height - 4}" text-anchor="end" font-size="10" fill="#6b7385">${esc(clockEnd)}</text>
</svg>
</figure>`
}

/** The durable readings, complete: what a later re-analysis needs and nothing invented. */
function samplesCsv(samples: readonly BiometricSample[], origin: number): string {
  const header =
    'elapsed_s,timestamp_ms,hr_bpm,rmssd_ms,sdnn_ms,pnn50_pct,mean_rr_ms,anxiety_index,alert_level,signal_quality,beat_count,reliable,confidence,motion_g'
  const rows = samples.map((s) =>
    [
      ((s.timestampMs - origin) / 1000).toFixed(0),
      s.timestampMs,
      s.hr,
      s.rmssd.toFixed(2),
      s.sdnn.toFixed(2),
      s.pnn50.toFixed(2),
      s.meanRr.toFixed(1),
      s.anxietyIndex.toFixed(4),
      s.alertLevel,
      s.signalQuality.toFixed(3),
      s.beatCount,
      s.isReliable ? 1 : 0,
      s.confidence.toFixed(3),
      s.motionLevel === null ? '' : s.motionLevel.toFixed(4)
    ].join(',')
  )
  return [header, ...rows].join('\n')
}

function esc(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

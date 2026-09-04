/**
 * Fear-moment diagnosis: pulls one session's durable record from Firestore and renders a
 * self-contained HTML page plotting the stored signals against the session's timestamped
 * notes, so a marked fear moment can be read against what the pipeline saw at that instant.
 *
 * The decision tree it serves (see thesis ch. 5 discussion):
 *   raw HR/RMSSD flat at the mark            -> subject or baseline problem
 *   anxietyHrv rose but the index stayed low -> fusion dilution / smoothing lag
 *   confidence or hrvQuality low at the mark -> attribution gate (movement)
 *   index rose but late                      -> window/smoothing latency
 *
 * Usage (from the desktop/ directory, so `firebase` resolves and .env.local is found):
 *   VRET_EMAIL=... VRET_PASSWORD=... node tools/session-report.mjs <sessionId> [outFile]
 *
 * Credentials come from the environment and are never stored; the script signs in as the
 * therapist, so the security rules admit exactly what the console itself could read.
 */

import { readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { initializeApp } from 'firebase/app'
import { getAuth, signInWithEmailAndPassword } from 'firebase/auth'
import {
  collection,
  doc,
  getDoc,
  getDocs,
  getFirestore,
  orderBy,
  query
} from 'firebase/firestore'

const here = dirname(fileURLToPath(import.meta.url))

function loadEnv() {
  const text = readFileSync(join(here, '..', '.env.local'), 'utf8')
  const env = {}
  for (const line of text.split(/\r?\n/)) {
    const m = line.match(/^([A-Z_]+)=(.*)$/)
    if (m) env[m[1]] = m[2].trim()
  }
  return env
}

const sessionId = process.argv[2]
const outFile = process.argv[3] ?? `session-${sessionId}.html`
if (!sessionId) {
  console.error('Usage: VRET_EMAIL=... VRET_PASSWORD=... node tools/session-report.mjs <sessionId> [outFile]')
  process.exit(1)
}
const email = process.env.VRET_EMAIL
const password = process.env.VRET_PASSWORD
if (!email || !password) {
  console.error('Set VRET_EMAIL and VRET_PASSWORD in the environment (the therapist account).')
  process.exit(1)
}

const env = loadEnv()
const app = initializeApp({
  apiKey: env.VITE_FIREBASE_API_KEY,
  authDomain: env.VITE_FIREBASE_AUTH_DOMAIN,
  projectId: env.VITE_FIREBASE_PROJECT_ID
})

const auth = getAuth(app)
await signInWithEmailAndPassword(auth, email, password)
const db = getFirestore(app)

const sessionSnap = await getDoc(doc(db, 'sessions', sessionId))
if (!sessionSnap.exists()) {
  console.error(`Session ${sessionId} not found (or not owned by ${email}).`)
  process.exit(1)
}
const session = sessionSnap.data()

const chunksSnap = await getDocs(
  query(collection(db, 'sessions', sessionId, 'sampleChunks'), orderBy('fromMs'))
)
const samples = chunksSnap.docs
  .flatMap((d) => d.data().samples ?? [])
  .sort((a, b) => a.t - b.t)

const alertsSnap = await getDocs(
  query(collection(db, 'sessions', sessionId, 'alerts'), orderBy('t'))
)
const alerts = alertsSnap.docs.map((d) => d.data())

const notesSnap = await getDocs(
  query(collection(db, 'sessions', sessionId, 'notes'), orderBy('writtenAt'))
)
const startedAtMs = session.startedAt?.toMillis?.() ?? samples[0]?.t ?? 0
const notes = notesSnap.docs.map((d) => {
  const n = d.data()
  return {
    text: n.text ?? '',
    // A note taken during the session carries the elapsed clock; anchor it on the start.
    t: typeof n.elapsedMs === 'number' ? startedAtMs + n.elapsedMs : n.writtenAt?.toMillis?.() ?? null
  }
})

if (samples.length === 0) {
  console.error('Session has no stored samples.')
  process.exit(1)
}

const baseline = session.baseline ?? null
const payload = {
  sessionId,
  status: session.status ?? null,
  baseline,
  samples,
  alerts,
  notes,
  t0: samples[0].t
}

const html = `<!doctype html>
<meta charset="utf-8">
<title>Session ${sessionId}</title>
<style>
  body { font: 13px system-ui, sans-serif; margin: 24px; background: #fafafa; color: #1a2233; }
  h1 { font-size: 16px; } h2 { font-size: 13px; margin: 18px 0 4px; }
  canvas { background: #fff; border: 1px solid #d8dce6; display: block; width: 100%; }
  .legend span { margin-right: 14px; } .sw { display: inline-block; width: 10px; height: 10px; margin-right: 4px; }
</style>
<h1>Session ${sessionId} — ${payload.samples.length} samples, ${alerts.length} alerts, ${notes.length} notes</h1>
<div id="charts"></div>
<script>
const D = ${JSON.stringify(payload)};
const t0 = D.t0, span = D.samples[D.samples.length - 1].t - t0 || 1;
const mmss = (ms) => { const s = Math.round(ms / 1000); return String(Math.floor(s / 60)) + ':' + String(s % 60).padStart(2, '0'); };

function panel(title, seriesDefs, opts = {}) {
  const wrap = document.getElementById('charts');
  const h = document.createElement('h2'); h.textContent = title; wrap.appendChild(h);
  const legend = document.createElement('div'); legend.className = 'legend';
  for (const s of seriesDefs) legend.innerHTML += '<span><span class="sw" style="background:' + s.colour + '"></span>' + s.label + '</span>';
  wrap.appendChild(legend);
  const c = document.createElement('canvas'); wrap.appendChild(c);
  const W = c.clientWidth || 1100, H = 170, dpr = window.devicePixelRatio || 1;
  c.width = W * dpr; c.height = H * dpr; c.style.height = H + 'px';
  const ctx = c.getContext('2d'); ctx.scale(dpr, dpr);
  const pad = { l: 44, r: 8, t: 8, b: 18 };
  const values = seriesDefs.flatMap((s) => D.samples.map(s.get).filter((v) => v !== null && isFinite(v)));
  const extra = (opts.lines ?? []).map((l) => l.y);
  let min = Math.min(...values, ...extra), max = Math.max(...values, ...extra);
  if (opts.min !== undefined) min = opts.min; if (opts.max !== undefined) max = opts.max;
  if (min === max) { min -= 1; max += 1; }
  const x = (t) => pad.l + ((t - t0) / span) * (W - pad.l - pad.r);
  const y = (v) => H - pad.b - ((v - min) / (max - min)) * (H - pad.t - pad.b);

  ctx.strokeStyle = '#e4e7ef'; ctx.fillStyle = '#7a8299'; ctx.font = '10px system-ui';
  for (let i = 0; i <= 4; i++) {
    const v = min + ((max - min) * i) / 4, yy = y(v);
    ctx.beginPath(); ctx.moveTo(pad.l, yy); ctx.lineTo(W - pad.r, yy); ctx.stroke();
    ctx.fillText(v.toFixed(Math.abs(max - min) < 5 ? 2 : 0), 4, yy + 3);
  }
  for (let ms = 0; ms <= span; ms += 60000) ctx.fillText(mmss(ms), x(t0 + ms) - 8, H - 4);

  // Notes: labelled vertical lines. Alerts: triangles, held ones hollow.
  for (const n of D.notes) if (n.t !== null) {
    ctx.strokeStyle = '#9333ea'; ctx.beginPath(); ctx.moveTo(x(n.t), pad.t); ctx.lineTo(x(n.t), H - pad.b); ctx.stroke();
    ctx.fillStyle = '#9333ea'; ctx.fillText(n.text.slice(0, 18), Math.min(x(n.t) + 3, W - 90), pad.t + 9);
  }
  for (const a of D.alerts) {
    const xx = x(a.t), colour = a.level === 'HIGH' ? '#d92020' : '#e07a2c';
    ctx.beginPath(); ctx.moveTo(xx, pad.t + 2); ctx.lineTo(xx - 4, pad.t + 10); ctx.lineTo(xx + 4, pad.t + 10); ctx.closePath();
    if (a.held) { ctx.strokeStyle = colour; ctx.stroke(); } else { ctx.fillStyle = colour; ctx.fill(); }
  }
  for (const l of opts.lines ?? []) {
    ctx.strokeStyle = l.colour; ctx.setLineDash([4, 4]);
    ctx.beginPath(); ctx.moveTo(pad.l, y(l.y)); ctx.lineTo(W - pad.r, y(l.y)); ctx.stroke(); ctx.setLineDash([]);
  }
  for (const s of seriesDefs) {
    ctx.strokeStyle = s.colour; ctx.lineWidth = 1.4; ctx.beginPath(); let pen = false;
    for (const smp of D.samples) {
      const v = s.get(smp);
      if (v === null || !isFinite(v)) { pen = false; continue; }
      const xx = x(smp.t), yy = y(v);
      pen ? ctx.lineTo(xx, yy) : ctx.moveTo(xx, yy); pen = true;
    }
    ctx.stroke();
    if (s.markHeld) for (const smp of D.samples) if (smp.hrvHeld) {
      const v = s.get(smp); if (v === null) continue;
      ctx.fillStyle = '#b91c1c'; ctx.fillRect(x(smp.t) - 1.5, y(v) - 1.5, 3, 3);
    }
  }
}

const b = D.baseline;
panel('Heart rate (bpm)', [{ label: 'HR', colour: '#1d4fd7', get: (s) => s.hr ?? null }],
  b ? { lines: [{ y: b.hr, colour: '#1d4fd7' }] } : {});
panel('RMSSD (ms) — red squares are held windows', [{ label: 'RMSSD', colour: '#d93b30', get: (s) => s.rmssd ?? null, markHeld: true }],
  b ? { lines: [{ y: b.rmssd, colour: '#d93b30' }] } : {});
panel('Anxiety index and unfused terms — dashed: alert thresholds', [
  { label: 'index (smoothed)', colour: '#e07a2c', get: (s) => s.anxietyIndex ?? null },
  { label: 'from HRV', colour: '#d93b30', get: (s) => s.anxietyHrv ?? null },
  { label: 'from HR', colour: '#1d4fd7', get: (s) => s.anxietyHr ?? null }
], { min: 0, max: 1, lines: [{ y: 0.30, colour: '#e07a2c' }, { y: 0.50, colour: '#d92020' }] });
panel('Trust and motion', [
  { label: 'confidence', colour: '#0f8a5f', get: (s) => s.confidence ?? null },
  { label: 'hrvQuality', colour: '#7a5cd6', get: (s) => s.hrvQuality ?? null },
  { label: 'motion (g)', colour: '#7a8299', get: (s) => s.motion ?? null }
], { min: 0, max: 1 });
</script>`

writeFileSync(outFile, html)
console.log(`Wrote ${outFile}: ${samples.length} samples, ${alerts.length} alerts, ${notes.length} notes.`)
console.log('Read it against the marks: flat raw metrics -> subject/baseline; anxietyHrv up but index low -> dilution;')
console.log('confidence/hrvQuality low at the mark -> attribution gate; index late -> window latency.')
process.exit(0)

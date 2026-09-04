import { useEffect, useRef } from 'react'

import type { Waveform } from '@domain/biometrics'

/**
 * The scrolling raw PPG trace.
 *
 * The excerpt arrives once per second carrying the last ten seconds of the green channel, so
 * consecutive excerpts overlap by nine. Drawn naively, the trace jumps a full second each
 * update and the display reads as laggy even though delivery is sub-second. This component
 * accumulates the samples and scrolls the view continuously on a requestAnimationFrame clock,
 * so the trace glides at the wall-clock rate while new data lands at whatever cadence the
 * channel provides. Nothing is interpolated: where no sample exists the line simply is not
 * drawn, so a stalled stream appears as a trace sliding away from the right edge — and after a
 * short grace the scroll freezes rather than manufacturing motion for a stream that stopped.
 *
 * A raw canvas rather than uPlot, because this draws one polyline sixty times a second and
 * needs none of a chart's furniture — axes on a raw optical signal in sensor counts would
 * label numbers nobody reads.
 */

/** Width of the visible window, in signal time. */
const VIEW_MS = 8_000
/** Samples older than this are dropped from the buffer. */
const KEEP_MS = 20_000
/** With no update for this long the scroll freezes instead of sliding an old trace away. */
const STALL_MS = 3_000
/** A gap wider than this many nominal sample spacings breaks the line rather than bridging it. */
const GAP_FACTOR = 3
/** The published excerpt spans this long when full — mirrors the phone's WAVEFORM_WINDOW_SECONDS. */
const EXCERPT_MS = 10_000
/** The phone decimates the excerpt to this many points — mirrors MAX_WAVEFORM_POINTS. */
const EXCERPT_MAX_POINTS = 250

const TRACE_INK = '#1D4FD7'

interface Buffer {
  times: number[]
  values: number[]
}

export function WaveformChart({
  waveform,
  height = 120
}: {
  readonly waveform: Waveform | null
  readonly height?: number
}): JSX.Element {
  const container = useRef<HTMLDivElement>(null)
  const canvas = useRef<HTMLCanvasElement>(null)

  const buffer = useRef<Buffer>({ times: [], values: [] })
  /** Maps signal time onto the animation clock: signalMs was current at perfMs. */
  const anchor = useRef<{ signalMs: number; perfMs: number } | null>(null)
  const lastUpdatePerf = useRef<number>(0)

  useEffect(() => {
    if (waveform === null || waveform.green.length === 0) {
      buffer.current = { times: [], values: [] }
      anchor.current = null
      return
    }

    /*
     * Per-sample spacing. A full excerpt may have been decimated, in which case it spans the
     * excerpt window regardless of its length; a partial one (session just started) is
     * undecimated and spaced at the true sampling rate.
     */
    const n = waveform.green.length
    const spacing =
      n >= EXCERPT_MAX_POINTS ? EXCERPT_MS / n : 1000 / Math.max(1, waveform.samplingHz)

    const buf = buffer.current
    const newestKept = buf.times.length === 0 ? -Infinity : buf.times[buf.times.length - 1]!
    for (let i = 0; i < n; i++) {
      // The excerpt's timestamp marks its newest sample; earlier ones count back from it.
      const t = waveform.timestampMs - (n - 1 - i) * spacing
      // Overlap with the previous excerpt is skipped; only genuinely new samples append.
      if (t > newestKept + spacing / 2) {
        buf.times.push(t)
        buf.values.push(waveform.green[i]!)
      }
    }
    const cutoff = buf.times[buf.times.length - 1]! - KEEP_MS
    while (buf.times.length > 0 && buf.times[0]! < cutoff) {
      buf.times.shift()
      buf.values.shift()
    }

    const perfNow = performance.now()
    lastUpdatePerf.current = perfNow

    /*
     * The scroll clock re-anchors only when it has drifted visibly. Re-anchoring on every
     * update would make the scroll speed jitter with delivery timing, which is the stepping
     * this component exists to remove.
     */
    const a = anchor.current
    const estimate = a === null ? null : a.signalMs + (perfNow - a.perfMs)
    if (estimate === null || Math.abs(waveform.timestampMs - estimate) > 2_000) {
      anchor.current = { signalMs: waveform.timestampMs, perfMs: perfNow }
    }
  }, [waveform])

  useEffect(() => {
    let frame = 0

    const draw = (): void => {
      frame = requestAnimationFrame(draw)

      const element = canvas.current
      const wrap = container.current
      if (element === null || wrap === null) return

      const dpr = window.devicePixelRatio || 1
      const width = wrap.clientWidth
      if (element.width !== width * dpr || element.height !== height * dpr) {
        element.width = width * dpr
        element.height = height * dpr
        element.style.width = `${width}px`
        element.style.height = `${height}px`
      }

      const ctx = element.getContext('2d')
      if (ctx === null) return
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
      ctx.clearRect(0, 0, width, height)

      const a = anchor.current
      const { times, values } = buffer.current
      if (a === null || times.length < 2) return

      const perfNow = performance.now()
      // A stalled stream freezes the view instead of scrolling its last trace off-screen.
      const clock = Math.min(perfNow, lastUpdatePerf.current + STALL_MS)
      const viewEnd = a.signalMs + (clock - a.perfMs)
      const viewStart = viewEnd - VIEW_MS

      let start = times.length - 1
      while (start > 0 && times[start - 1]! >= viewStart) start--
      if (start >= times.length - 1) return

      let min = Infinity
      let max = -Infinity
      for (let i = start; i < values.length; i++) {
        const v = values[i]!
        if (v < min) min = v
        if (v > max) max = v
      }
      const span = max - min || 1
      const pad = height * 0.12

      const x = (t: number): number => ((t - viewStart) / VIEW_MS) * width
      const y = (v: number): number => height - pad - ((v - min) / span) * (height - 2 * pad)

      const nominalGap =
        ((times[times.length - 1]! - times[start]!) / (times.length - 1 - start)) * GAP_FACTOR

      ctx.strokeStyle = TRACE_INK
      ctx.lineWidth = 1.5
      ctx.lineJoin = 'round'
      ctx.beginPath()
      let penDown = false
      for (let i = start; i < times.length; i++) {
        const t = times[i]!
        if (t > viewEnd) break
        if (penDown && t - times[i - 1]! > nominalGap) penDown = false
        if (penDown) {
          ctx.lineTo(x(t), y(values[i]!))
        } else {
          ctx.moveTo(x(t), y(values[i]!))
          penDown = true
        }
      }
      ctx.stroke()
    }

    frame = requestAnimationFrame(draw)
    return () => cancelAnimationFrame(frame)
  }, [height])

  return (
    <div ref={container} className="waveform-wrap" style={{ width: '100%' }}>
      <canvas ref={canvas} />
    </div>
  )
}

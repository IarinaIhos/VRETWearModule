import { useEffect, useRef, useState } from 'react'
import uPlot from 'uplot'
import 'uplot/dist/uPlot.min.css'

/**
 * Chart furniture, taken from the console's ink rather than uPlot's defaults.
 *
 * Canvas cannot read CSS custom properties, so these are the literal values of `--ink-soft` and
 * a tenth-opacity `--ink`. They are the one place in the app a colour is not a token.
 */
const AXIS_INK = '#4a5c86'
const GRID_INK = 'rgba(16, 39, 94, 0.1)'
const AXIS_FONT = '11px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif'

interface Hover {
  readonly left: number
  readonly top: number
  readonly x: string
  readonly points: readonly { readonly label: string; readonly colour: string; readonly value: string }[]
}

export interface Series {
  readonly label: string
  readonly colour: string
  readonly values: readonly number[]
}

/** A shaded span of the x axis — an alert window, or a stretch of unusable signal. */
export interface Band {
  readonly from: number
  readonly to: number
  readonly colour: string
}

interface Props {
  readonly x: readonly number[]
  readonly series: readonly Series[]
  readonly height?: number
  readonly xIsTime?: boolean
  readonly bands?: readonly Band[] | undefined
  /**
   * Fixed drawing width in pixels.
   *
   * Given for long recordings, where fitting the whole session into the panel squeezes
   * thousands of readings into a few hundred pixels and the line stops being legible. The chart
   * is drawn at its natural width and the container scrolls instead.
   */
  readonly width?: number | undefined
  /**
   * uPlot's own legend, off by default on charts that already name themselves in a heading —
   * a row of live values under every chart is four extra rows of text down a report.
   */
  readonly showLegend?: boolean | undefined
  /** Axis captions. A chart of unlabelled numbers is a shape, not a measurement. */
  readonly xLabel?: string | undefined
  readonly yLabel?: string | undefined
  /** Formats x tick values — used to show elapsed seconds as mm:ss. */
  readonly formatX?: ((value: number) => string) | undefined
  /**
   * Draws a dot per reading.
   *
   * Worth it on a live chart, where it shows that data is arriving — a flat line with visible
   * points reads as "unchanged", the same line without them reads as "stopped".
   */
  readonly showPoints?: boolean | undefined
}

/**
 * Canvas-based line chart.
 *
 * uPlot rather than an SVG charting library because of what this has to draw: a PPG waveform
 * refreshing every second, and session reports running to thousands of points per signal. An
 * SVG chart creates a DOM node per point and starts dropping frames well before that; a canvas
 * redraw does not care how many points it is given.
 *
 * The chart instance is created once and fed new data on update. Recreating it per render would
 * discard the canvas and any interaction state every second.
 */
export function LineChart({
  x,
  series,
  height = 180,
  xIsTime = false,
  bands,
  width,
  showLegend = true,
  xLabel,
  yLabel,
  formatX,
  showPoints = false
}: Props): JSX.Element {
  const container = useRef<HTMLDivElement>(null)
  const chart = useRef<uPlot | null>(null)

  /** What the pointer is currently over, or null when it has left the plot. */
  const [hover, setHover] = useState<Hover | null>(null)

  // Read through refs for the same reason as bands: the hooks are installed once.
  const seriesRef = useRef(series)
  seriesRef.current = series
  const formatXRef = useRef(formatX)
  formatXRef.current = formatX
  const xRef = useRef(x)
  xRef.current = x

  /*
   * Bands are read through a ref inside the draw hook rather than captured in it.
   *
   * The hook is installed once when the chart is created; closing over the prop would freeze
   * whichever value existed at that moment, and the shading would never update.
   */
  const bandsRef = useRef<readonly Band[]>(bands ?? [])
  bandsRef.current = bands ?? []

  // Rebuilt only when the shape of the chart changes - number of series, labels, colours.
  const signature = series.map((s) => `${s.label}:${s.colour}`).join('|')

  useEffect(() => {
    const element = container.current
    if (element === null) return

    const options: uPlot.Options = {
      width: width ?? element.clientWidth ?? 600,
      height,
      padding: [8, 8, 0, 0],
      legend: { show: showLegend && series.length > 1 },
      cursor: { drag: { x: false, y: false }, points: { size: 7 } },
      scales: {
        x: { time: xIsTime },
        /*
         * A constant signal still has to draw.
         *
         * uPlot given min === max produces a zero-height scale and renders nothing — which is
         * exactly what a perfect run of signal quality at 1.0 looks like. Padding a degenerate
         * range means "this value never changed" appears as a flat line rather than an empty
         * card the reader has to interpret as a fault.
         */
        y: {
          range: (_u: uPlot, min: number, max: number): [number, number] => {
            if (!Number.isFinite(min) || !Number.isFinite(max)) return [0, 1]
            if (min === max) {
              const pad = Math.abs(min) < 1 ? 0.5 : Math.abs(min) * 0.1
              return [min - pad, max + pad]
            }
            const pad = (max - min) * 0.08
            return [min - pad, max + pad]
          }
        }
      },
      /*
       * A faint grid, not a dark one. The previous values were dark-theme colours and rendered
       * as near-black rules over a cream card, competing with the line they exist to support.
       */
      axes: [
        {
          stroke: AXIS_INK,
          grid: { stroke: GRID_INK, width: 1 },
          ticks: { show: false },
          font: AXIS_FONT,
          ...(xLabel === undefined ? {} : { label: xLabel, labelSize: 26, labelFont: AXIS_FONT }),
          // Read through the ref so the axis formatter can change without rebuilding the chart.
          ...(formatX === undefined
            ? {}
            : {
                values: (_u: uPlot, ticks: number[]) =>
                  ticks.map((tick) => formatXRef.current?.(tick) ?? String(tick))
              })
        },
        {
          stroke: AXIS_INK,
          grid: { stroke: GRID_INK, width: 1 },
          ticks: { show: false },
          font: AXIS_FONT,
          ...(yLabel === undefined ? {} : { label: yLabel, labelSize: 26, labelFont: AXIS_FONT })
        }
      ],
      series: [
        {},
        ...series.map((s, index) => ({
          label: s.label,
          stroke: s.colour,
          width: 2,
          // Only the measured series gets points; a baseline reference line is not sampled data
          // and dotting it would imply it was.
          points: { show: showPoints && index === 0, size: 4.5, fill: s.colour }
        }))
      ],
      hooks: {
        /*
         * Values under the pointer.
         *
         * uPlot's own legend is a fixed row beneath the chart; a therapist reading a peak wants
         * the numbers where they are looking, not at the bottom of the card.
         */
        setCursor: [
          (u: uPlot) => {
            const index = u.cursor.idx
            const left = u.cursor.left ?? -1
            if (index === null || index === undefined || left < 0) {
              setHover(null)
              return
            }

            const xValue = u.data[0]?.[index]
            if (xValue === undefined || xValue === null) {
              setHover(null)
              return
            }

            const fmt = formatXRef.current
            setHover({
              left,
              top: u.cursor.top ?? 0,
              x: fmt === undefined ? String(xValue) : fmt(xValue),
              points: seriesRef.current.map((s, seriesIndex) => {
                const value = u.data[seriesIndex + 1]?.[index]
                return {
                  label: s.label,
                  colour: s.colour,
                  value:
                    value === undefined || value === null || !Number.isFinite(value)
                      ? '—'
                      : formatValue(value)
                }
              })
            })
          }
        ],
        // Drawn before the lines so a shaded window sits behind the data rather than over it.
        drawClear: [
          (u: uPlot) => {
            const ctx = u.ctx
            for (const band of bandsRef.current) {
              const left = u.valToPos(band.from, 'x', true)
              const right = u.valToPos(band.to, 'x', true)
              ctx.save()
              ctx.fillStyle = band.colour
              ctx.fillRect(left, u.bbox.top, Math.max(2, right - left), u.bbox.height)
              ctx.restore()
            }
          }
        ]
      }
    }

    /*
     * Created with the data it should already be showing.
     *
     * A chart that is rebuilt for any reason must not come back empty and wait for something
     * else to fill it — that dependency between two effects is exactly what made scrolling
     * blank the line.
     */
    const instance = new uPlot(
      options,
      [xRef.current, ...seriesRef.current.map((s) => s.values)] as uPlot.AlignedData,
      element
    )
    chart.current = instance

    // A fixed-width chart must not be resized to its container — that is the whole point of it.
    const observer = new ResizeObserver(() => {
      instance.setSize({ width: width ?? element.clientWidth, height })
    })
    observer.observe(element)

    return () => {
      observer.disconnect()
      instance.destroy()
      chart.current = null
    }
    // Keyed on `signature`, not on `series` itself: the array is rebuilt on every render, so
    // depending on it would destroy and recreate the canvas once a second.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    /*
     * `formatX` is deliberately not a dependency.
     *
     * Callers pass it inline, so it is a new function on every render — and with it in this
     * list, any state change anywhere in the parent tore the chart down and rebuilt it. The
     * rebuilt instance started empty and the data effect below did not re-fire, because `x` and
     * `series` had not changed. Scrolling a chart wiped its line.
     */
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [signature, height, xIsTime, width, showLegend, xLabel, yLabel, showPoints])

  useEffect(() => {
    const instance = chart.current
    if (instance === null) return
    instance.setData([x, ...series.map((s) => s.values)] as uPlot.AlignedData)
  }, [x, series])

  // Bands can change without the data changing — a redraw is needed either way.
  useEffect(() => {
    chart.current?.redraw()
  }, [bands])

  /*
   * The wrapper carries the fixed width too, not just uPlot's canvas.
   *
   * Left to size itself the div fills its container, uPlot's canvas overflows it, and the
   * scroll container measures nothing to scroll — the chart is simply clipped, and the end of
   * the recording becomes unreachable.
   */
  return (
    <div
      className="chart-wrap"
      style={width === undefined ? undefined : { width, flex: 'none' }}
      onMouseLeave={() => setHover(null)}
    >
      <div ref={container} className="chart" />
      {hover !== null && (
        <div
          className="chart-tip"
          style={{ left: hover.left, top: Math.max(8, hover.top - 12) }}
          role="status"
        >
          <div className="chart-tip-x num">{hover.x}</div>
          {hover.points.map((point) => (
            <div className="chart-tip-row" key={point.label}>
              <span className="swatch" style={{ background: point.colour }} />
              <span className="chart-tip-label">{point.label}</span>
              <span className="num">{point.value}</span>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}

/** Enough precision to be useful, not so much that it reads as false accuracy. */
function formatValue(value: number): string {
  if (Number.isInteger(value)) return String(value)
  return Math.abs(value) >= 100 ? value.toFixed(0) : value.toFixed(1)
}

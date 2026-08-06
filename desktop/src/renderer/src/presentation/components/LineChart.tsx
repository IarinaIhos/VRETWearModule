import { useEffect, useRef } from 'react'
import uPlot from 'uplot'
import 'uplot/dist/uPlot.min.css'

export interface Series {
  readonly label: string
  readonly colour: string
  readonly values: readonly number[]
}

interface Props {
  readonly x: readonly number[]
  readonly series: readonly Series[]
  readonly height?: number
  readonly xIsTime?: boolean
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
export function LineChart({ x, series, height = 180, xIsTime = false }: Props): JSX.Element {
  const container = useRef<HTMLDivElement>(null)
  const chart = useRef<uPlot | null>(null)

  // Rebuilt only when the shape of the chart changes - number of series, labels, colours.
  const signature = series.map((s) => `${s.label}:${s.colour}`).join('|')

  useEffect(() => {
    const element = container.current
    if (element === null) return

    const options: uPlot.Options = {
      width: element.clientWidth || 600,
      height,
      padding: [8, 8, 0, 0],
      legend: { show: series.length > 1 },
      cursor: { drag: { x: false, y: false } },
      scales: { x: { time: xIsTime } },
      axes: [
        { stroke: '#8b9aa8', grid: { stroke: '#2b3743', width: 1 }, ticks: { show: false } },
        { stroke: '#8b9aa8', grid: { stroke: '#2b3743', width: 1 }, ticks: { show: false } }
      ],
      series: [
        {},
        ...series.map((s) => ({ label: s.label, stroke: s.colour, width: 2, points: { show: false } }))
      ]
    }

    const instance = new uPlot(options, [[], ...series.map(() => [])] as uPlot.AlignedData, element)
    chart.current = instance

    const observer = new ResizeObserver(() => {
      instance.setSize({ width: element.clientWidth, height })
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
  }, [signature, height, xIsTime])

  useEffect(() => {
    const instance = chart.current
    if (instance === null) return
    instance.setData([x, ...series.map((s) => s.values)] as uPlot.AlignedData)
  }, [x, series])

  return <div ref={container} className="chart" />
}

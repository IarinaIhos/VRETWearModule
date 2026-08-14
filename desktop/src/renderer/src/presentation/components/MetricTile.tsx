import type { AlertMetric } from '@domain/biometrics'
import { deviation, deviationClass, deviationLabel } from '@domain/comparison'

interface Props {
  readonly label: string
  readonly value: string
  readonly unit?: string | undefined
  readonly metric?: AlertMetric | undefined
  readonly reading?: number | undefined
  readonly baseline?: number | undefined
  readonly tone?: 'plain' | 'flag' | 'alarm' | undefined
  readonly footnote?: string | undefined
}

/**
 * One live value, with the baseline it is judged against.
 *
 * The deviation line is the reason this component exists rather than a bare number: a therapist
 * cannot read a raw RMSSD without knowing what this patient's resting figure is.
 */
export function MetricTile({
  label,
  value,
  unit,
  metric,
  reading,
  baseline,
  tone = 'plain',
  footnote
}: Props): JSX.Element {
  const d =
    metric !== undefined && reading !== undefined && baseline !== undefined
      ? deviation(metric, reading, baseline)
      : null

  return (
    <div className={tone === 'plain' ? 'tile' : `tile ${tone}`}>
      <span className="lab">{label}</span>
      <div className="val">
        {value}
        {unit !== undefined && <small> {unit}</small>}
      </div>
      {d !== null && d.meaningful && (
        <span className={`delta ${deviationClass(d)}`}>{deviationLabel(d)}</span>
      )}
      {d !== null && !d.meaningful && <span className="delta steady">at baseline</span>}
      {footnote !== undefined && <span className="delta steady">{footnote}</span>}
    </div>
  )
}

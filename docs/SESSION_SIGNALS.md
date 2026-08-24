# Session signals — acquisition and computation

What the system measures while a patient is inside an exposure scene, where each number comes
from, and what it can and cannot support a conclusion about.

Scope: the **session** phase only (`SessionPhase.ACTIVE` / `PAUSED`). The calibration phase
produces the `CalibrationProfile` every threshold here is judged against, and is documented
separately; this document treats that profile as an input.

---

## 1. What is actually acquired

**One signal: the PPG green channel.** Everything a therapist sees during a session — heart
rate, RMSSD, pNN50, SDNN, the anxiety index, every alert — is derived from that single optical
waveform. There is no second physiological input in the session path.

| | |
|---|---|
| Sensor | Samsung Health Tracking Service, `PPG_GREEN` tracker |
| Fallback | `PPG_CONTINUOUS` with `{GREEN, IR, RED}` when `PPG_GREEN` is unsupported |
| Nominal rate | 25 Hz (`NOMINAL_PPG_HZ`, metadata only — never used in a calculation) |
| Per-sample status | `GREEN_STATUS`; `0` means usable |
| Transport | Wear `ChannelClient` stream on path `/ppg`, newline-delimited JSON |

The two tracker types key their data differently — `PpgSet.PPG_GREEN` versus
`PpgGreenSet.PPG_GREEN` — and reading the wrong key returns the type default rather than an
error, i.e. a silent stream of zeroes. `SamsungSensorDataSource.emitPpg` therefore tries both
keys and takes the first non-zero result.

Green is the only channel used. IR and RED are transported but never analysed.

### Why green only

Green light is absorbed strongly by haemoglobin and penetrates shallowly, which gives the best
pulsatile contrast at the wrist. IR and RED are retained in the packet because they cost
nothing to carry and would be needed for SpO₂, which this system does not compute.

### The watch's own heart rate is *not* used

The watch also streams `HrPacket` on the message path `/hr`, carrying the sensor's own HR and
its `ibiList` of inter-beat intervals. This feeds `watchHeartRate` and is **logged as a
cross-check only** — it never enters the metric pipeline. The `hr` in every stored reading is
derived from the phone's own beat detection.

That is deliberate: it distinguishes "the sensor sees nothing" from "we are reading the PPG
values wrongly", which are otherwise indistinguishable failures. It does mean the two heart
rates can disagree on screen, and the one in the record is always the derived one.

---

## 2. Packets and the rolling window

Samples arrive in batches. `PpgPacket` carries `timestampMs` and `endTimestampMs` for the
batch, plus parallel `green` and `greenStatus` lists.

`PpgWindow` (`domain/analysis/PpgWindow.kt`) holds a **30-second rolling window**
(`DEFAULT_WINDOW_MS = 30_000`) and is the unit HRV is actually defined over. Thirty seconds is
long enough for RMSSD to be stable across enough beats, short enough that a therapist sees a
genuine change rather than a smeared average.

Two properties of the window matter for interpretation:

**Timestamps are real, not assumed.** `PpgWindow.add` spreads a packet's samples evenly across
the interval the watch reported for *that batch*:

```
step = (endMs - startMs) / (n - 1)
tᵢ   = startMs + round(step × i)
```

Assuming a fixed 25 Hz would silently distort every interval whenever the sensor delayed or
dropped a batch.

**The sampling rate is measured, not declared.** `effectiveSamplingHz()` returns

```
round((n - 1) × 1000 / spanMs)
```

and that measured value — not the nominal 25 — is what the band-pass filter is designed
against and what converts peak positions into milliseconds.

A window is analysable only when `samplingHz > 0`, `green.size > samplingHz` (at least one
second of signal) and `endMs > startMs`.

---

## 3. Cadence

`ANALYSIS_INTERVAL_MS = 1_000` — the window is re-analysed **once per second**, on its own
coroutine, independent of packet arrival.

> **Consecutive readings are not independent.** A 30-second window advanced by one second
> shares 29/30 of its samples with the previous one. Adjacent points on the live charts are
> heavily autocorrelated, and any statistic that assumes independent observations — a
> significance test over the sample series, a naive variance — will be wrong. Effective
> independence is roughly one reading per 30 seconds, not one per second.

---

## 4. Beat detection

`domain/analysis/PpgBeatDetector.kt`. PPG is smoother and noisier than ECG and rides on a large
drifting DC offset, so raw local maxima are unusable — the dicrotic notch alone would double
the apparent beat rate and halve RMSSD.

**1. Quality mask.** `usable[i] = (greenStatus[i] == 0)`. If the status list length doesn't
match the sample count, everything is accepted (no per-sample status reported).

```
signalQuality = count(usable) / n
```

**2. Quality gate.** If `signalQuality < MIN_QUALITY (0.6)` the window is abandoned — empty
result, quality reported. Set above one half deliberately: an HRV figure from a window where a
large minority of samples are flagged bad looks like data but is not, and it would drive the
therapist's alerts.

**3. DC removal.** The green channel sits on an offset of well over a million counts. Filtering
that directly makes the filter's zero-state startup transient dwarf the pulse, so the mean is
subtracted first.

**4. Band-pass.** A `Biquad` (Audio EQ Cookbook formulation, corners derived from the *measured*
rate) applied via `filtfilt` — forwards then backwards:

| | |
|---|---|
| Low corner | 0.5 Hz (30 bpm) — removes baseline wander |
| High corner | 4.0 Hz (240 bpm) — removes high-frequency noise and the dicrotic notch |

Running it twice cancels the phase shift, so detected peaks stay aligned with the beats that
produced them, and doubles the roll-off.

**5. Peak picking.**

- Threshold = `percentile(filtered, 0.90) × 0.35`. A high percentile rather than the maximum,
  so a residual filter edge transient or a movement spike cannot set the bar above every real
  pulse. If the reference is ≤ 0, no peaks.
- A candidate must exceed the threshold, be a local maximum, and be marked usable.
- **Refractory period — baseline-derived during a session.** Within it, the larger of the two
  candidates wins. The default is 300 ms (200 bpm ceiling), and calibration uses it because no
  baseline exists yet. A session derives it from the patient's own resting rhythm instead:
  `refractoryFromBaseline(baselineMeanRR) = clamp(baselineMeanRR / 2, 300, 400) ms`. The
  band-pass attenuates the dicrotic notch but does not remove it, and at a slow resting rate
  (RR ≈ 900 ms) the notch trails the systolic peak by ~350–450 ms — outside a fixed 300 ms
  refractory, so every beat counted twice pinned session RMSSD near 100 ms regardless of the
  patient. Half the calibrated beat period keeps the notch inside the dead zone; the 400 ms
  ceiling keeps genuine beats detectable up to 150 bpm when the rate rises under exposure.

**6. Sub-sample refinement.** A parabola is fitted through each peak and its two neighbours, and
its vertex taken as the true peak position, with the offset clamped to ±0.5 samples.

This step is not cosmetic. At 25 Hz samples are 40 ms apart, so integer peak positions quantise
every beat-to-beat difference to a multiple of 40 ms. Because RMSSD squares those differences,
the quantisation swamps a genuine resting variability of ~20 ms and inflates the figure
several-fold. **Without parabolic interpolation, RMSSD from 25 Hz PPG is not a physiological
measurement.**

**7. Intervals.**

```
RRᵢ = round((peakᵢ₊₁ - peakᵢ) × 1000 / samplingHz)
```

computed from the *refined* fractional positions.

**8. Plausibility filter.** `BeatPlausibility` keeps only `300 ms ≤ RR ≤ 2000 ms` (200–30 bpm).
Anything outside is an artefact — movement, lost optical contact, or a missed beat — and a
single spurious interval swamps RMSSD.

**9. Artefact filter (Malik's rule).** `MalikFilter` rejects any interval more than 20 % away
from the median of its four nearest neighbours. Rejected intervals are dropped, never
interpolated, and the series remembers where the holes are (`RrSeries` segments) so no
successive difference is ever taken across a gap. This catches isolated artefacts that pass
the absolute bounds — a missed beat read as one double-length interval, a single spurious
peak. What it cannot catch is *systematic* double-detection, where the corrupted intervals
outnumber the real ones and drag the local median with them; that failure mode is closed by
the baseline-derived refractory (step 5) and, as a last line, the session quality gate (§6).

---

## 5. Derived metrics

`domain/analysis/HrvMetrics.kt`, over the surviving interval list `RR₁…RRₙ` (ms). Let
`Δᵢ = RRᵢ₊₁ - RRᵢ`.

| Metric | Formula | Notes |
|---|---|---|
| `meanRr` | `mean(RR)` | ms |
| `rmssd` | `√(mean(Δᵢ²))` | ms. Primary short-term HRV measure; drops sharply under acute stress |
| `pnn50` | `count(\|Δᵢ\| > 50) / count(Δ) × 100` | % |
| `sdnn` | `√(mean((RRᵢ - mean(RR))²))` | ms — population SD (divisor *n*, not *n−1*) |
| `hr` | `⌊60000 / meanRr⌋` | bpm, integer-truncated |
| `anxietyIndex` | `clamp((RMSSD_base − RMSSD_now) / RMSSD_base, 0, 1)` | unitless 0–1 |

All return `0` on an empty or single-element interval list.

The **anxiety index is purely a fractional RMSSD drop** relative to this patient's own baseline
— it is not a composite of several signals, and it is clamped at 0, so an RMSSD *above*
baseline (relaxation) reads as 0 rather than negative. Relative rather than absolute because
resting RMSSD varies enormously between people; a fixed threshold would be meaningless across
patients.

`sdnn` and `meanRr` are computed, streamed and stored, but **are not alert metrics** — nothing
thresholds on them. They exist for the report and for post-hoc analysis.

**The published session RMSSD is not the raw window figure.** It is the median of the last 5
windows that passed the quality gate (§6) — the session-time counterpart of the median
calibration takes across its own windows, at the cost of ~5 s of latency on RMSSD only. The
anxiety estimator is fed this same gated figure, so the estimate and the chart can never
disagree about what the HRV value was.

---

## 6. Reliability and the session quality gate

```
isReliable = beatCount ≥ 5 && signalQuality ≥ 0.6 && hrvQuality ≥ 0.5
```

(`MIN_INTERVALS_FOR_HRV = 5`.) `beatCount` on the stored sample is the number of **surviving
intervals**, not raw peaks. RMSSD over fewer than five intervals is too unstable to act on,
regardless of how clean the samples were.

`hrvQuality` is the detection-quality weight: the beat-count consistency term multiplied by
the interval-plausibility term (the RMSSD/SDNN ratio, whose value near 2 is the fingerprint of
peak/notch alternation). Motion is deliberately **not** in it — this gate is about whether the
beats were readable, not whether the wrist was still; motion is handled by weighting so a
moving window still contributes. The threshold is `MotionConfig.WINDOW_QUALITY_MIN = 0.5`, and
it is **the same constant calibration gates its windows on** — one standard on purpose, so
live figures are never judged against a baseline built to a stricter ruler than they were.
Before this gate existed, `signalQuality` could read 100 % over systematic double-detection
(the sensor approves every sample; it knows nothing about beats), which is how a session once
reported "mean quality 100 %" while RMSSD was pinned at ~100 ms of pure artefact.

**Hold semantics.** A window that fails the gate does not publish its own HRV figures. The
last gate-passing window's `rmssd`/`sdnn`/`pnn50`/`meanRr` are republished instead, flagged
`hrvHeld = true` — junk never reaches the screen, and a held figure is never dressed up as a
fresh measurement. If nothing has passed the gate yet this session, the raw figures go out but
are marked unreliable by their own low `hrvQuality`. Held windows are unreliable by
construction (their `hrvQuality` is the failing window's), so they cannot fire alerts and are
excluded from summary statistics.

An unreliable reading is still computed, still emitted, still charted and still stored — but it
does not move alert state and it is excluded from every summary statistic.

---

## 7. What one reading contains

`BiometricSample` — emitted once per second, charted live, and written to Firestore verbatim:

```
timestampMs     window end (snapshot.endMs), not wall-clock now
hr, rmssd, pnn50, sdnn, meanRr   — the HRV four are the gated/held figures, not raw (§6);
                                   rmssd is additionally the 5-window median (§5)
anxietyIndex    0..1
alertLevel      worst level active across all metrics at this instant
signalQuality   0..1, fraction of window the sensor approved
beatCount       surviving intervals in the window
hrvQuality      0..1 detection-quality weight this window earned (§6)
hrvHeld         true when the HRV figures are a republished trusted window's, not this one's
isReliable      derived, see §6
```

`hrvQuality` and `hrvHeld` are stored in the Firestore chunk record — a held 46.5 and a
shakily measured 46.5 are different clinical facts that read identically from the values
alone, and the chunk is the only place the difference survives the session. The RTDB live
payload does not carry them yet; live, their effect reaches the console through `reliable`
and `confidence`. Adding them there (and a "held" treatment in the console UI) is an open
follow-up.

---

## 8. Alerting

`domain/analysis/AlertThresholds.kt` and `AlertEvaluator.kt`. Every threshold is a proportion of
this patient's own calibrated baseline. Nothing is an absolute physiological constant — that is
the entire point.

| Metric | Direction | Elevated | High |
|---|---|---|---|
| `RMSSD` | falls under stress | −30 % from baseline | −50 % |
| `HEART_RATE` | rises under stress | +15 % | +30 % |
| `PNN50` | falls under stress | −40 % | −60 % |
| `ANXIETY_INDEX` | rises under stress | ≥ 0.30 absolute | ≥ 0.50 |

The anxiety index is exempt from baseline scaling because it is *already* expressed as a drop
from baseline; its own baseline is zero by definition.

**Evaluation rules**

- Unreliable samples return no alerts **and do not touch alert state** — otherwise the system
  would be alerting on sensor dropout rather than on the patient.
- A metric whose baseline calibrated to `0` is skipped entirely. A proportion of zero is zero,
  so every reading — including one identical to baseline — would breach. Patients with very low
  resting variability calibrate exactly this way.
- **Escalation is immediate.** A worse level is taken on the reading that produces it.
- **De-escalation requires hysteresis**: the value must recover past the threshold by 10 %
  before the alert clears, so a metric oscillating around its threshold does not flap.
- **Sustained breaches repeat every 30 s** (`repeatIntervalMs`). A therapist interrupted twice a
  second stops reading alerts at all.
- `overallLevel()` is the worst level currently active across all four metrics, and is what
  lands in the sample's `alertLevel`.

Each `Alert` carries the value, the baseline it was judged against, the threshold it crossed,
and escalating `suggestedActions` (`DECREASE_INTENSITY` / `PAUSE_SESSION` at ELEVATED;
`STOP_SESSION` first at HIGH) which the desktop renders as buttons.

---

## 9. Session-level aggregation

`SessionSummaryBuilder` accumulates as the session runs, so the summary exists the moment the
session stops rather than requiring a replay.

Per metric (`MetricSummary`): `baseline`, `minimum`, `mean`, `maximum`, and
`worstDeviationPercent` — the largest movement away from baseline **in the concerning
direction** (max for rising metrics, min for falling), signed so it always reads as "this is how
far the wrong way it went".

Session-wide (`SessionSummary`):

- `sampleCount` / `reliableSampleCount`, and `dataCoverage = reliable / total`
- `meanSignalQuality` — over **all** samples, including unreliable ones
- `alertsByLevel`, `alertsByMetric`, `totalAlerts`, `peakAlertLevel`
- `timeInLevelMs` — time attributed to the level in force *until* each reading arrived
- `durationMs`

Metric statistics come **only from reliable readings**; coverage is reported separately so a
poor recording is visible rather than hidden.

---

## 10. Limits worth stating before drawing conclusions

**There is no notion of a scene in the data model.** This is the significant one. Samples carry
a timestamp and nothing else about what the patient was being shown. `INCREASE_INTENSITY` /
`DECREASE_INTENSITY` are addressed to the VR consumer over RTDB and are not recorded against
the biometric record; session `events` currently carry phase changes only. Attributing a
physiological response to a *specific scene* therefore cannot be done from the stored record —
only by manual correlation against session notes, which are timestamped. Per-scene efficiency
needs a scene/stimulus marker written into the session record first.

**One sensor, one modality.** Every metric is a transform of the same green waveform. They are
not independent corroborating measurements: a PPG artefact moves all of them together, which is
what `signalQuality` and `isReliable` exist to catch.

**Thirty-second lag.** A reading reflects the preceding 30 seconds. A sharp response is visible
about half a window after it begins and persists about a window after it ends.

**Autocorrelation.** See §3 — one independent observation per ~30 s, not per second.

**Motion is a confidence signal, not a second measurement.** The accelerometer channel (added
with the motion-aware release) weights how much each window's HRV and HR are believed, matches
readings against activity-matched baselines, and lets the cadence filter strip step-locked
intervals — but it does not measure arousal. A patient walking calmly and a patient walking
anxiously present the same motion level; only the (motion-degraded) cardiac signal separates
them, with correspondingly reduced confidence.

**Wrist PPG HRV is not ECG HRV.** Pulse arrival time varies with vascular tone, adding jitter
that inflates short-term variability measures. Absolute RMSSD values are not comparable with
chest-strap or clinical ECG figures. Within-patient, within-session *change* is the meaningful
quantity, which is what the relative thresholds are built on.

**Terminology to reconcile:** several comments in `AlertThresholds` and `AlertEvaluator` refer
to the baseline as the "ECG baseline", from an earlier design in which calibration used
`ECG_ON_DEMAND`. The running calibration path captures PPG. The code is consistent — it reads
whatever `CalibrationProfile` calibration produced — but the comments are stale and will
mislead a reader of the documentation.

---

## Source map

| Concern | File |
|---|---|
| Sensor acquisition, tracker selection, status keys | `wear/…/data/sensor/SamsungSensorDataSource.kt` |
| Packet shapes | `wear/…/data/sensor/SensorDataSource.kt` |
| Transport | `wear/…/data/channel/WearChannelDataSource.kt` |
| Windowing, effective rate | `mobile/…/domain/analysis/PpgWindow.kt` |
| Filtering, plausibility bounds | `mobile/…/domain/analysis/SignalFilters.kt` |
| Beat detection | `mobile/…/domain/analysis/PpgBeatDetector.kt` |
| Metric formulas | `mobile/…/domain/analysis/HrvMetrics.kt` |
| Thresholds | `mobile/…/domain/analysis/AlertThresholds.kt` |
| Alert state machine | `mobile/…/domain/analysis/AlertEvaluator.kt` |
| Aggregation | `mobile/…/domain/analysis/SessionSummaryBuilder.kt` |
| Orchestration, cadence | `mobile/…/domain/repository/SessionRepositoryImpl.kt` |

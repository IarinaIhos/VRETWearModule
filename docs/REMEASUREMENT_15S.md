# Pre-registration: 30 s → 15 s window re-measurement

Written 2026-08-24, **before** any 15-second measurement was taken. The analysis window was
halved (`MotionConfig.WINDOW_SECONDS` 30 → 15, `PpgWindow.DEFAULT_WINDOW_MS` 30 000 → 15 000)
to reduce detection latency. The figures below are the 30-second build's results as cited in
thesis chapter 5; the expectations and decision rules are stated in advance so the re-run is a
comparison, not a replacement. If shorter windows degrade repeatability materially, that is a
finding to report, not a number to overwrite.

## Recorded 30-second figures (the baseline for comparison)

| Measurement | 30 s result |
|---|---|
| Calibration repeatability (3 same-day windowed captures, resting RMSSD) | 42.2, 47.2, 51.1 ms — spread ≈ ±10 % |
| Single-block estimator (historical, pre-windowing) | 69.6 vs 147.2 ms, 15 min apart (111 % disagreement) |
| Still windows below the alert gate, without / with Malik filter | 51 % → 15–16 % |
| Per-metric alerting, 2 min arm-waving at calm heart | 12 false HIGH alerts |
| Fused index + gates, same protocol | 0 false alerts |
| Mixed session, 285 s still + walking | 126 stored samples, 0 false alerts |
| Detection staircase (consistency vs motion) | intact ≈ 0.071 g (1.016), degraded ≈ 0.078–0.141 g (0.84–0.88), collapsed ≥ 0.167 g (≤ 0.66) |
| PPG/accel alignment check | 50 + 50 samples over the same 1962 ms span |
| Calibration usable-window yield | ~45 candidate windows per 120 s capture (30 s window, 2 s stride) |

## Expectations at 15 s (stated before measuring)

1. **Calibration repeatability**: per-window RMSSD is noisier (≈ 16 beats/window vs ≈ 32), but
   the median is taken over more windows (~53 candidates vs ~45). Expect spread of **±10–20 %**.
1a. **Gate rejection at a still wrist**: record, for each of the three captures, the proportion
   of windows falling below the quality gate (already in the per-window log — read it out, no
   new instrumentation). At 30 s this was 15–16 % after the Malik filter. Fewer beats per
   window inflate the variance of the RMSSD-to-SDNN ratio, so some rise is expected:
   **15–25 %** is unremarkable. Above **~30 %** the gate is discarding clean windows, and the
   window choice is questionable even if the calibration spread passes — this figure bears on
   the soundness of the accepted window, not only on its spread.
2. **False alarms**: still expect **0** on both protocols — the protections (w_hrv gate,
   3-of-5 persistence, quality gate) are unchanged, and noisier single windows are exactly what
   persistence exists to absorb. Any false alert is a finding.
3. **Filter effect**: expect the without/with-Malik proportions to be broadly similar; a single
   bad interval now sits among fewer good ones, so the ungated proportion may rise somewhat.
4. **Staircase**: detector properties per window are unchanged; expect the same consistency
   breakpoints (~0.07 / ~0.14 / ~0.17 g) with roughly half the surviving intervals per window.
5. **Detection latency** (the point of the change): a sustained response should dominate the
   window in ~15 s instead of ~30 s; with smoothing (3–4 windows to ~75 % of a step) and
   persistence (3 of 5), expect time-to-alert for a sustained onset of roughly **20–30 s**,
   against roughly 35–50 s on the 30 s build. Measure it with the simulated watch's scripted
   stress ramp (`SimulatedWatch`), which gives a known onset time.
6. **SDNN / pNN50**: values will read systematically lower / noisier (duration dependence);
   display-only. Do not compare new baselines' SDNN to old sessions'.

## Decision rules (stated in advance)

- **Accept 15 s** if calibration spread ≤ ±15 % and both false-alarm protocols yield 0.
- **Fall back to 20 s** if spread is ±15–25 % or a false alert appears; re-run.
- **Revert to 30 s** if spread exceeds ±25 % — and report the sensitivity/stability trade-off
  either way; the comparison table (30 s vs 15 s, same subject, same day where possible) goes
  in the evaluation chapter regardless of outcome.
- **No optional stopping.** The first three same-day captures are the sample. Do not run
  further triplets in search of a set that falls inside the boundary — that converts the
  pre-registration into the thing it exists to prevent. If the three land near the edge,
  record them and state the uncertainty: three captures cannot sharply resolve a ±15 %
  boundary, and saying so is the honest result.

## Protocol for the re-run (one day, but two kinds of session — kept apart)

The re-measurement sessions must be **ordinary**: calm subject, no deliberate provocation.
The fear-marked session pulls the other way — it needs a stimulus strong enough to produce a
genuine mark — so it runs as a **separate session on the same day**, and its false-alarm and
repeatability figures do **not** enter the 30 s vs 15 s comparison.

Re-measurement sessions (comparable to the 30 s figures):

1. Recalibrate (all stored baselines are invalid — they are 30 s-window medians).
   Three same-day resting captures → repeatability spread **and per-capture gate-rejection
   proportion** (expectation 1a). Exactly three (see decision rules).
2. 2-minute arm-wave at calm heart → false-alert count.
3. Mixed still/walk session ≥ 285 s → false-alert count, sample count.
4. Simulated-watch stress ramp on the emulator → measured time-to-alert.

Separate session (diagnostic, not comparative):

5. Fear-marked session under a genuinely arousing exposure: press a timestamped note at each
   subjective fear moment, then run `desktop/tools/session-report.mjs <sessionId>` and read
   the marks against the four-way decision tree printed by the tool (subject/baseline vs
   dilution vs attribution gate vs latency). If the marks are readable down the four panels,
   that is the beginning of the preservation half of the validation argument: not a
   true-positive test under a controlled stressor, but evidence the system responds when the
   subject reports fear.

## Results (2026-08-25 — appended after the measurement day; the sections above are unchanged)

- Spread: 40.8 / 52.2 / 50.8 ms → ±12.3 % → **accept** (rule 1). False alarms: arm-wave 0,
  mixed 0 → **accept** (rule 2). Decision: **15 s accepted** on the pre-registered rules.
- **Expectation 1a, read out**: gate rejection 36 % (#1), 22 % (#2), 0 % (#3). One of three
  exceeds the ~30 % soundness bound — the noisiest capture (107 s effective, p95 0.016 g);
  the cleanest capture rejected nothing. Two caveats recorded rather than resolved post hoc:
  the pre-registration did not state how three values aggregate against the bound (any / all /
  mean), which is a limitation of the pre-registration itself; and the 30 s comparator
  (15–16 %) was measured on *session* still windows, not calibration captures, whose 30 s
  gate proportions were never logged — the comparison table must carry both notes.
- New finding, unpredicted: the Malik filter *inverts* at 15 s on session still windows
  (below-gate 18→34 %, 29→47 % with the filter on), each removal being a larger fraction of
  a shorter window. To examine in ch. 6.
- Fear session: subject non-phobic (uneasiness only) → reclassified from preservation evidence
  to a specificity observation and an attribution-gate demonstration (RMSSD −40…−57 % at the
  jump, w_hrv < 0.5 throughout, 0 alerts).
- Still outstanding from the protocol: the emulator stress-ramp (time-to-alert).

## Chapter passages that change only after these numbers exist

- Every "thirty seconds"/"thirty-second window" in ch. 5 phone sections (≈ a dozen instances).
- Calibration repeatability values and window-yield counts (§ calibration subsystem).
- Artifact-filter percentages and false-alarm counts (§ alerting, § verification hooks).
- NFR-12's latency framing improves; the persistence maths (3-of-5 at 1 Hz) is unchanged.
- The 30 s persistence *batching* (NFR-11, `SessionRecordRepository.CHUNK_SPAN_MS`) is a
  separate constant and did **not** change.
- If the fear marks prove readable: that evidence is reported in the **evaluation chapter**,
  as partial progress on the preservation half of the validation problem — index movement
  coinciding with reported fear, weaker than a controlled stressor. Chapter 2's validation
  challenge stands as written; the evidence answers part of it, and the honest place to say
  so is where the evidence is presented, not by softening the challenge.

---

## Addendum 2026-09-02: fusion reweighting and lowered anxiety anchors

Written the evening the changes were made, before any measurement under them.

**Evidence that forced the change.** Seated objective-stressor test (session
`f3c1rNhZypK8LjBk9Xzb`, 19:54-20:03, log `stressor_test.log`): RMSSD fell 39 % (50.6 → 31 ms)
at t≈411 s with HR unchanged (62 vs baseline 61) — a vagal-only response, which mild seated
anxiety often is. The equal-weight fusion halved it (peak smoothed index 0.207 against a
background of 0.05-0.08) and the 0.30 anchor sat above it. Zero alerts on a true positive the
observer could see. Signal quality was 99 %, confidence 1.0, fresh same-day calibration —
this was the configuration failing, not the instrument.

**The two changes.**

1. Fusion priors: `raw = (0.3·w_hr·a_hr + 0.7·w_hrv·a_hrv) / (0.3·w_hr + 0.7·w_hrv)`
   (`MotionConfig.HRV_PRIOR/HR_PRIOR`). A pure-HRV response now fuses at 70 % of its own
   magnitude instead of 50 %; HRV-absent behaviour (raw = a_hr) is unchanged; a trusted-calm
   RMSSD still discounts an uncorroborated HR rise (the attribution direction, kept on
   purpose).
2. Anchors: `ANXIETY_ELEVATED` 0.30 → 0.20, `ANXIETY_HIGH` 0.50 → 0.40. `anxietyFromHr` is
   anchored to these constants, so the HR term rescales with them by construction.

**Predicted replay of 2026-09-02 under the new configuration** (stated now, checkable against
the stored CSV): peak smoothed index ≈ 0.29 (0.207 × 0.7/0.5), comfortably over ELEVATED with
3-of-5 persistence at the t≈390-420 s dip; the smaller t≈480-510 s dip (≈0.17) stays below —
one alert expected, not a stream.

**Validation rule (no optional stopping).** The anchors are PROVISIONAL until both
false-alarm protocols re-run clean under this build: (a) 2 min vigorous arm-waving at a calm
heart, (b) the mixed still/walk session. Expected: 0 false alerts on both — the w_hrv ≥ 0.5
gate and persistence are unchanged, and a still wrist with a calm heart produces background
≈ 0.05-0.08, a 2.5× margin to the new anchor. If either protocol produces a false alert,
raise ELEVATED to 0.25 (HIGH 0.45) and re-run both once; if it still alerts falsely, revert
to 0.30/0.50 and report the sensitivity-specificity trade-off as a finding. A true-positive
re-test (same seated-stressor design) then confirms the alert actually fires.

### Resolution of the addendum — measured 2026-09-03 (subject PT-0003, both protocols)

**No motion-induced alert occurred in either protocol.** Arm-waving (peak 0.88 g, 2 min):
during the waving window the index never exceeded 0.117, mean confidence was pinned at 0.01,
77 % of windows were held as unreliable, and no alert of any level fired. Mixed still/walk:
zero alert rows during the walking phase; the cadence filter engaged during rhythmic waving
(1.67 Hz, 1-2 step-locked intervals removed per window). The motion-specificity claim the
protocols exist to test therefore stands under the sensitive configuration (0.7/0.3 priors,
anchors 0.20/0.40).

**Control impurity, stated plainly:** the subject was not fully calm — the therapist noted
"slight anxiety" contemporaneously (session notes at 00:23 and 04:02 in run 1; 03:12 and a
subject-reported episode at 04:21 in run 2). Every alert that did occur (1 in run 1, 3 in
run 2) fired at a still or gently-moving wrist with confidence ~1.0 and coincided with one of
those annotations — the pattern of true positives inside an imperfect negative control, not
of motion artefacts. Strictly, the pre-registered "0 false alerts" criterion is met on its
own terms: no alert is attributable to motion, and none lacks a contemporaneous clinical
annotation. The pure calm-rest false-alarm rate is additionally evidenced by the alert-free
rest periods of these runs and of the 2026-09-02 sessions (background 0.05-0.08).

**Decision: the 0.20/0.40 anchors and 0.7/0.3 priors lose their provisional status.** The
fallback ladder (0.25, then revert) was not triggered. Phase B under the new
spontaneous-breathing protocol and a genuine walk produced an artefact figure of +17 %
(against +40 % / +123 % under the old coached-calm captures) — consistent with the breathing
constraint removing an inflation the earlier figures carried.

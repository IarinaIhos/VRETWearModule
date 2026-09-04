# Chapter 5 blueprint — mapping the outline onto the system as built

A section-by-section plan: what each section should contain, the concrete classes/files it
describes, the measured numbers to cite, the figures to draw, and — where it matters — what
must *not* be claimed. Everything here is anchored to code that exists and measurements that
were made; nothing is aspirational.

---

## ⚠ One structural correction before writing

The outline places **Beat Detection (5.6.3), Artifact Handling (5.6.4) and Anxiety Estimation
(5.6.5) under "Watch Application"**. In the system as built, none of that runs on the watch.
The watch is deliberately a thin sensing transport — it acquires and streams; **all analysis
executes on the phone** (`mobile/…/domain/analysis/`), a decision made for CPU and battery
budget and documented in the code ("R-peak detection deliberately happens on the phone, where
there is CPU budget for it — the watch only transports samples").

Two ways to resolve it — pick one and stay consistent:

- **Recommended:** retitle 5.6 to *"Wearable Sensing and Signal-Processing Pipeline"*. It then
  honestly covers the watch's acquisition (5.6.1–5.6.2) and the phone-resident analysis
  (5.6.3–5.6.5) as one pipeline, which is how the data actually flows. 5.8 keeps the phone's
  *application* concerns (relay, commands, persistence).
- Alternative: keep 5.6 strictly the watch app (architecture, state machine, foreground
  service, command listener) and move 5.6.3–5.6.5 into a new "Signal Processing" section
  before 5.7.

An examiner who reads "the watch detects beats" and then finds `PpgBeatDetector` in the
`mobile` module will question everything else. State the placement decision explicitly and
give its rationale — it is a *strength* of the design, not an inconvenience.

---

## 5.1 Functional Requirements

Derive them from what exists; every one below is implemented and demonstrable.

- FR: therapist authentication (email/password; therapists are the only principals — patients
  are records, never accounts).
- FR: patient management — creation with clinical data; identity held separately and revealed
  only on demand; archive rather than delete.
- FR: two-phase calibration — mandatory seated resting capture; optional movement capture,
  therapist-guided, skippable for scenarios that keep the patient seated.
- FR: full remote session lifecycle from the desktop (calibrate / start / pause / resume /
  stop) with per-command delivery feedback; the phone and watch are never touched during use.
- FR: live monitoring at 1 Hz — HR, RMSSD, pNN50, SDNN, anxiety index, signal quality, wrist
  motion, confidence; raw PPG waveform display.
- FR: motion-aware anxiety estimation with per-patient baselines.
- FR: alerting on the fused anxiety index with suggested therapist actions
  (decrease intensity / pause / stop), persistence and hold semantics.
- FR: durable session records — samples, alerts, baselines, summary — and post-session reports.
- FR: timestamped clinical notes (per patient and per session), saved at the moment of typing.
- FR: relay presence monitoring (phone online/offline, watch reachability) surfaced to the
  therapist with reasons.
- FR: VR headset integration — one-time device linking per console (the id read from the
  headset's idle overlay; no discovery by design), scene control (start / stop / pause /
  resume), absolute floor teleportation with clamping, and live headset telemetry (app state,
  current floor, elevator, battery, presence) — forward reference to 5.11.

## 5.2 Non-Functional Requirements

The interesting NFRs are the ones the implementation visibly serves — cite the mechanism:

- **Unattended operation:** phone and watch run headless; foreground services; commands are a
  protocol (pending → acknowledged → completed/failed) precisely because nobody watches the
  relay ("never delivered" must be distinguishable from "delivered but failed").
- **Data integrity:** the phone is the *sole* writer of biometric data; window de-duplication
  guards `sampleCount`/`dataCoverage`; gap-aware RMSSD/pNN50 never take a difference across a
  removed beat; reliability (`isReliable`) is decided once, on the phone, and stored.
- **Safety of interpretation:** no window is ever discarded — corrupt windows are weighted to
  exactly zero; the anxiety display holds rather than blanks; low confidence can never *clear*
  an alert; the cadence filter refuses to act when the rhythm may genuinely be at cadence.
- **Privacy (GDPR Art. 9):** identity in its own subcollection so erasure and access control
  are targetable; identity never loaded by list/session/live views; EU data region
  (irreversible after creation); patients have no credentials.
- **Security:** all access authorised per-therapist in database rules; renderer CSP admits no
  remote script — RTDB forced onto websockets rather than widening `script-src`
  (a deliberate trade, worth a paragraph).
- **Real-time behaviour:** 1 Hz analysis cadence; live node overwritten in place so bandwidth
  is constant and a late-joining console syncs instantly.
- **Robustness:** bounded channel opens (8 s) so a missing peer degrades instead of
  deadlocking; motion capture strictly subordinate to PPG — its failure can never cost a
  session.

## 5.3 Positioning

**5.3.1 Problem statement.** VRET needs an objective, continuous arousal measure; clinical
options (ECG, chest straps) are intrusive and break immersion; consumer wrist PPG is
accessible but motion-corrupted precisely when exposure scenarios involve movement, and
fixed thresholds are meaningless across patients (resting RMSSD varies enormously between
individuals — cite the two-patients example from `AlertEvaluatorTest`).

**5.3.2 Position.** A consumer smartwatch made clinically usable by: per-patient two-phase
calibration; motion-aware *confidence weighting* instead of discarding; activity-matched
baselines; and a therapist-in-the-loop design — the system informs, the clinician decides
(quote the design doc: telemetry is "not suitable for closed-loop control. The therapist is
the control loop"). Explicitly *not* a diagnostic device.

## 5.4 Use Case Specifications

Actors: **Therapist** (the only human actor with an account), **Patient** (wears devices;
interacts with nothing), **Phone relay** and **VR application** as system actors.

Use cases: authenticate; manage patients (add, view identity on demand); calibrate (extend:
movement calibration); conduct session (start/pause/resume/stop); monitor live; respond to
alert; drive the headset (link device, control the scene, change floors); annotate (notes);
review report. «include» presence monitoring (phone and headset).

**5.4.2 Flow diagram:** reuse the end-to-end sequence from `docs/DATA_MODEL.md` §7 — select
patient → create session → sessionIndex → binding via `activeSessionId` → CALIBRATE → baseline
→ START → 1 Hz live + chunked persistence → alert path → STOP → summary → report.

## 5.5 Conceptual Architecture

The deployment picture. Contents:

- **Topology diagram (Figure):** Watch ⇄ Phone over Wear OS Data Layer (channels `/ppg`,
  `/accel`, `/ecg`; messages `/cmd`, `/hr`, `/state`); Phone ⇄ Firebase; Desktop ⇄ Firebase;
  Headset ⇄ Firebase (Unity SDK — commands in, telemetry and presence out). **No edge between
  any two of desktop, phone and headset; no edge from watch to any network.**
- The mediation principle: every inter-device interaction goes through Firebase; the watch is
  Firebase-free and the phone is its sole gateway.
- The two-store split and why: Firestore = durable record + the *binding mechanism*
  (`therapists/{uid}.activeSessionId`); RTDB = ephemeral only (live, commands, presence,
  ownership mirror) for latency and server-side `onDisconnect`.
- **The read/write matrix (Table):**

| | Firestore | RTDB |
|---|---|---|
| Phone | writes record, baselines, chunks, summaries; observes `activeSessionId` | writes `live`, `presence`, `sessionIndex`; reads `commands` |
| Desktop | reads/writes clinical data; writes `activeSessionId` | writes `commands`, `sessionIndex`; reads `live`, `presence` |
| Watch | — | — |
| Headset (Unity) | — | reads `commands` (`target: VR`) and `vrLink/{deviceId}`; writes `live/{id}/vr`, `presence/{deviceId}`, command statuses |

- One sentence on the phone as sole biometric writer and why (a desktop-authored record has
  silent gaps whenever the console is closed or disconnected).

## 5.6 Wearable Sensing and Signal-Processing Pipeline (retitled — see correction above)

**5.6.1 Application architecture.** Both Android apps: MVVM presentation over a
repository-centred domain layer, manual service-locator DI (`AppContainer`,
`WearAppContainer`), Compose UI. Two deliberate deviations to state: repositories are
*stateful domain services* owning the state machines and flows (not fetch-and-cache); and the
UI is an optional consumer — headless services drive the system, ViewModels merely observe
the same flows. Watch layering: `presentation / domain / data(sensor, channel) / service`.
Note the shared-instance lesson (one repository per process; the activity and command
listener previously built their own and the UI observed a state machine nothing was driving).

**5.6.2 Sensor acquisition and accelerometer–PPG synchronisation.**
- Samsung Health Tracking Service trackers: `PPG_GREEN` (fallback `PPG_CONTINUOUS`),
  `HEART_RATE_CONTINUOUS` (independent cross-check only — never feeds metrics),
  `ACCELEROMETER`. The dual key-set trap (`PpgSet` vs `PpgGreenSet`; absent keys return type
  defaults, i.e. silent zeros) is worth a paragraph as an SDK finding.
- Batch envelope: `timestampMs`/`endTimestampMs` + parallel sample lists; `AccelPacket`
  deliberately mirrors `PpgPacket` so one spreading implementation timestamps both.
- Samples spread evenly across the reported batch interval; **effective rate derived from real
  timestamps, nominal 25 Hz is metadata only**.
- Transport: newline-delimited JSON over `ChannelClient` (`/ppg`, `/accel`); messages for the
  low-rate paths. ECG's channel rationale (120 KB > message cap) even though ECG is unused in
  this deployment.
- Gravity reference **measured, not assumed**: 4141 counts across three orientations, ±1.25 %
  (table of the three runs is in `MotionConfig`); why 4096 nominal would have made a still
  wrist read 0.023 g and defeat the noise floor.
- **Alignment validation (the load-bearing result):** identical sample counts over identical
  spans — `ppg=50 over 1962 ms @25 Hz, accel=50 over 1962 ms @25.0 Hz`. Score motion over the
  PPG snapshot's own `[startMs, endMs]`, never "the last 30 s" (buffers are never in step).

**5.6.3 Beat detection** (`PpgBeatDetector`, `Biquad`).
Pipeline figure: status mask → 0.6 quality gate → DC removal (offset >10⁶ counts; startup
transient argument) → band-pass 0.5–4 Hz, Audio EQ Cookbook biquad, `filtfilt` for zero phase
→ peak picking at 90th-percentile × 0.35 with 300 ms refractory → **parabolic sub-sample
refinement** (the 40 ms quantisation argument: RMSSD squares differences, so integer peaks at
25 Hz swamp ~20 ms of genuine variability — without this step, RMSSD from 25 Hz PPG is not a
measurement) → RR extraction → absolute plausibility 300–2000 ms.

**5.6.4 Artifact handling and confidence weighting** (`MalikFilter`, `RrSeries`,
`CadenceFilter`, `MotionWindow`, `MotionConfidence`). The chapter's core. Structure as four
defences, each motivated by a measured failure:

1. **Malik local-median rule** — motivated by the relative-anomaly argument (at RR ≈ 920 ms a
   missed beat ≈ 1840 ms and an extra ≈ 460 ms both pass the absolute bounds); the
   RMSSD/SDNN evidence that the corruption was *isolated outliers* (ratio 1.44–1.55 ≈ √2
   single-outlier prediction, not ≈ 2.0 alternation); constant-size neighbourhood (the edge
   bug the tests caught); **reject, never interpolate** (a synthesised interval manufactures
   the quantity being measured); gap-aware metrics via segmented `RrSeries`.
2. **Detection-quality factor** `w_quality = w_consistency × w_ratio` — consistency
   (counted vs interval-implied rate) catches partial collapse; the RMSSD/SDNN ratio catches
   notch alternation that consistency is blind to (count and mean intact, timing destroyed);
   the danger direction (inflated RMSSD clamps the anxiety index to zero → masks anxiety).
3. **Motion weighting** — 30 s `MotionWindow`, per-window `motionLevel`/`activeFraction`;
   two-tier bands (HR tolerates motion longer than HRV); linear ramps reaching *exact* zero;
   `w_hrv = w_motion × w_quality`; unknown motion = trusted (a hardware gap must not read as
   violent movement). The exact-zero × EMA-no-update equivalence is what makes
   weight-to-zero mathematically identical to discarding with no discard path — cite the
   byte-identical estimator tests.
4. **Cadence rejection** (HR path only) — autocorrelation with subharmonic guard; the
   hardware finding that the wrist fundamental is the **stride** (~0.78 Hz measured), hence
   three harmonics (500/f, 1000/f, 2000/f); the ≥50 % **ambiguity guard** (a heart at 108 bpm
   during a 1.8 Hz walk *is* at cadence; deleting it manufactures bradycardia) — observed
   firing correctly on hardware.

Numbers to cite: staircase table (consistency vs motion; knee at 0.14–0.17 g; ceiling fixed
at 0.12 g as a *detector* property per-patient calibration may never raise); still-window
gating 51 % → 15–16 % after Malik (46 % → 16 % in the final session).

**5.6.5 Anxiety estimation and alert logic** (`AnxietyEstimator`, `AlertEvaluator`).
- Fusion is **prior-weighted, not an equal average** (changed 2026-09-02):
  `raw = (0.3·w_hr·a_hr + 0.7·w_hrv·a_hrv)/(0.3·w_hr + 0.7·w_hrv)` — RMSSD is the construct,
  HR the corroboration. Motivate with the measured failure: a seated stressor produced a 39 %
  RMSSD drop with HR unmoved, and the equal average halved it below every anchor. The priors
  cancel when HRV is zero-weighted (movement), so HR-only behaviour is unchanged; a
  trusted-calm RMSSD still discounts an uncorroborated HR rise (attribution, kept on purpose).
  a_hr is anchored piecewise to the alert-threshold constants (+15 % → ELEVATED, +30 % → HIGH)
  so it rescales with them by construction; confidence = max(w_hr, w_hrv); EMA
  `s += confidence·α·(raw − s)`, α = 0.3, **seeded** with the first raw value (a patient
  aroused at session start must not read calm for half a minute); zero total weight ⇒ hold,
  exactly. Anchors 0.20/0.40 (lowered from 0.30/0.50, same evidence), **provisional until the
  false-alarm protocols re-run** — see the 2026-09-02 addendum in REMEASUREMENT_15S.md.
- **Claims discipline for this subsection.** The *direction* of the priors is
  literature-supported (dual innervation: mild stress as vagal withdrawal moves the vagally
  mediated measures before the rate; HRV consistently more sensitive to anxiety than HR
  itself), but **0.7/0.3 is a tuned constant** — present it as tuned against the measured
  failure and pre-registered, never as derived from a source. Write RMSSD as *"predominantly
  vagally mediated"*, not a pure vagal readout — a published critique argues it is partly
  confounded by mean heart rate, and the hedge costs one word. And state the structural
  consequence honestly: weighting HRV higher raises exposure to HRV-specific corruption, so
  the ratio safety net and the post-Malik survivor gate are *more* load-bearing than under the
  equal average — which is why both exist and both are tested.
- **Anchor framing**: the 0.20/0.40 anchors are *consistent with* the acute-stress literature
  (typical mental-stress RMSSD decreases sit in the 20–40 % band, so ELEVATED ≈ a 29 % drop
  at a calm heart lies inside the observed response range, not below ordinary variation) but
  are *placed* by calibration against the system's own measured noise floor (background
  0.05–0.08, a 2.5× margin) — that is the correct justification structure: literature bounds
  the plausible band, one's own noise floor picks the point.
- Alerts: fused index is the **sole** trigger (raw metrics display-only) — motivate with the
  attribution argument and the measured case (arm-waving, HR 111 = +66 %, 12 false HIGH
  alerts before; 0 after); `w_hrv ≥ 0.5` gate (never `w_hr` — HR cannot attribute); 3-of-5
  persistence (kept separate from the gate: attribution vs transients); low confidence
  *holds* — never raises, never clears; 60 s bound then one-level downgrade; `held` flag
  persisted so the record distinguishes held from measured reports.
- Honest limitation: transient stimuli (jump scares) are attenuated by design — 30 s windows,
  smoothing, persistence. The system targets sustained arousal.

**5.6.6 Class and sequence diagrams.**
- Class diagram: the `analysis` package (`PpgWindow`, `MotionWindow`, `MotionSpectrum`,
  `PpgBeatDetector`, `Biquad`, `BeatPlausibility`, `MalikFilter`, `RrSeries`,
  `CadenceFilter`, `MotionConfidence`/`MotionWeights`, `AnxietyEstimator`, `AlertEvaluator`,
  `AlertThresholds`, `MotionConfig`, `SessionSummaryBuilder`) — pure Kotlin, no Android
  imports: that testability claim is backed by 103 unit tests (plus 17 on the wear module;
  the count dropped from 121 when the dead ECG path and its tests were removed, 2026-08-20).
- Sequence 1: one analysis tick — `analyseWindow`: locked dual snapshot → detect → Malik →
  consistency → weights → cadence(HR) → estimator → evaluator → emit/persist/publish.
- Sequence 2: command round trip — desktop write → RTDB → `CommandConsumer` ack →
  `beginCalibration` → watch `/cmd` → phase transitions → live channel → desktop stage.

**5.6.7 Technical details.** Watch: Samsung Galaxy Watch5 Pro (SM-R920), Wear OS, Samsung
Health Sensor SDK; targetSdk 36 permission split (BODY_SENSORS alone insufficient — the
per-sensor health permissions finding); `FOREGROUND_SERVICE_HEALTH`;
`HIGH_SAMPLING_RATE_SENSORS`; known limitation: `BODY_SENSORS_BACKGROUND` denied ⇒ screen-off
delivery constraint. Phone: Samsung SM-A042F. Kotlin + coroutines/Flow +
kotlinx.serialization throughout.

## 5.7 Calibration Subsystem

**5.7.1 Two-phase protocol.** Phase A: 120 s seated, mandatory; also measures the still-wrist
noise floor (p95) and level. **Capture conditions are part of the protocol** (2026-09-03):
quiet rest with *spontaneous breathing* — no relaxation or breathing exercises, because slow
deep breathing inflates RMSSD mechanically through respiratory sinus arrhythmia, and a
baseline captured that way biases every session reading towards arousal in a way no
downstream processing can undo. The baseline is defined as the *same-day maximal-calm
reference under that instruction* — the patient settled by rest, not coached; measured on
2026-09-02, the same subject's clean captures spanned 32–66 ms within an hour across states,
which is physiology (short-term RMSSD test-retest reliability is only moderate), not
instrument error. Phase B: 120 s standing/walking calmly, therapist-guided, **optional by
design** (skippable for seated scenarios; the session runs identically without it — cite the
bit-identical fallback test). Phase B extends A and can never damage it: on
failure the phone returns to `ready`, baseline intact. Driven by `CALIBRATE` /
`CALIBRATE_MOVING` commands; UI shows the same countdown for both.

**5.7.2 Baseline computation and plausibility gates.** Median of 30 s windows, stride 2 s
(~45 windows): (a) estimator match — SDNN is window-length dependent, so a 120 s block
systematically exceeds the 30 s session figures it is later compared against; (b) robustness
— each window passes the session's own quality machinery (inclusion at quality ≥ 0.5,
≥ 12 usable windows), then the median shrugs off survivors. Gates: full-capture consistency
≥ 0.80; resting values HR 35–120, RMSSD/SDNN ≤ 200 ms; moving values HR 40–150, ≤ 250 ms
(the resting gate encodes a seated assumption that would silently reject a healthy walking
baseline). **The headline validation number: same-subject baselines 69.6 vs 147.2 (+111 %)
under the single-block estimator → 42.2 / 47.2 / 51.1 (±10 %) across three same-day windowed
calibrations.**

**5.7.3 Per-patient parameter derivation.** `MotionConfig.fromCalibration`: `mFloor` = Phase A
p95; HRV low band = 3 × floor (clamped 0.02–0.05 g); **HRV high band never raised above the
measured detector knee (0.12 g) — a device property no patient's gait improves**; HR band
anchored to Phase B's measured walking level (×1.4, clamped 0.25–0.60 g). Activity-matched
baselines: RMSSD and HR baselines linearly interpolated between the seated and moving anchors
by the window's motion level — closes the orthostatic false positive (standing genuinely
lowers RMSSD and raises HR; judged against a seated baseline that physiology reads as
anxiety). The artefact figure `(RMSSD_B − RMSSD_A)/RMSSD_A` (+40 % / +123 % measured) —
**report it honestly**: at gentle movement it is dominated by residual measurement inflation
(direction is wrong for pure physiology), and it *cancels* because baseline and live readings
carry the same instrument response at the same activity level. A reporting value, never a
correction term.

## 5.8 Phone Application

**5.8.1 Architecture.** As 5.6.1 (shared pattern); emphasise the dual consumer design: the
same repository flows feed the on-phone UI *and* the headless `SessionSyncCoordinator`
fan-out. `SessionRepositoryImpl` as the orchestration heart (state machine, analysis loop,
per-session evaluator/estimator lifecycle).

**5.8.2 Communication with the watch.** Data Layer: capabilities (`vret_watch_app` /
`vret_phone_app`) for node discovery (log every candidate — `firstOrNull` over several nodes
is a silent coin-toss); channels vs messages and why; the **manifest pathPrefix trap** (an
undeclared channel path is never delivered, with no error on either side); the
**`WearableListenerService` lifetime trap** — services are destroyed moments after the
callback returns, so both command execution (watch) and channel reading (phone) must run on
process-lifetime scopes; a service-owned scope cancelled in-flight work with nothing logged.
Both were production bugs found and fixed during this work — strong "implementation findings"
material. Bounded channel opens (8 s) after the deadlock case; motion channel subordinate to
PPG.

**5.8.3 Headless operation and command handling.** `RelayForegroundService` (START_STICKY,
notification, auth-state driven); binding: snapshot listener on `activeSessionId` — release
old live node, bind new (and the session-handover rule: the desktop stops a running session
and *waits for the watch's phase* before rebinding, because the watch runs one state machine
that knows nothing of session ids); `CommandConsumer` protocol incl. idempotency on
reconnect and explicit failure for unknown targeted commands; presence via `.info/connected`
+ `onDisconnect` (only the server can report a dead phone); watch reachability polled (no
"watch went away" callback exists).

**5.8.4 Persistence and live relay.** `SessionRecordRepository`: 30 s sample chunks (60 writes
vs 1800 for a 30-min session); merge-not-overwrite for status; stored `reliable`,
`confidence`, `anxietyHrv`/`anxietyHr`, `motion` (absent ≠ zero), `held` on alerts — the
record carries enough to re-interpret every reading later. `LiveSessionPublisher`:
overwrite-in-place 1 Hz, `sessionIndex.active` maintenance (re-asserted per phase change),
live node removal at stop.

## 5.9 Desktop Application

**5.9.1 Interface architecture.** Electron + React 18 + TS; hexagonal: pure `domain/`,
`application/ports.ts` (`AuthGateway`, `PatientRepository`, `SessionRepository`,
`LiveChannel`, `CommandChannel`, `PresenceMonitor`, `NotesRepository`, `SessionIndexWriter`),
`infrastructure/firebase/` adapters, `composition.ts` as the single composition root; Zustand
stores as the ViewModel layer; hand-rolled discriminated-union routing (no router — no URLs
to be addressable by); minimal main process (window + CSP only).

**5.9.2 Communication with the data layer.** Firestore listeners + queries (the
composite-index/provable-query constraint: rules refuse queries they cannot prove safe, hence
the redundant-looking `therapistId` constraint); RTDB subscriptions; defensive mappers at the
boundary (short stored field names never cross into domain); **the CSP finding**: RTDB's
long-poll fallback is a script injection judged under `script-src`, so the fix was
`forceWebSockets()`, not admitting remote code into a renderer handling Art. 9 data — a
security-design paragraph examiners will like.

**5.9.3 Visualisation and monitoring.** 60-sample live window (constant scale: the same
physiological change must look the same in minute 1 and minute 20); baseline drawn beside
every live metric (a raw RMSSD means nothing without this patient's resting figure);
waveform; **wrist-motion tile + confidence, and the three-state trust banner**
(measured / reduced / held) — renders nothing while still so it cannot train the eye to
ignore it; the value holds, never blanks (a blank chart during movement is indistinguishable
from a calm patient).

**5.9.4 Real-time session control.** Stage machine `stageOf(status, hasBaseline, hasSummary)`
— status alone cannot distinguish an abandoned calibration from a completed session; per-stage
controls (only the one or two honest actions, never five greyed buttons);
`commandAvailability` (null presence ≠ offline — fail-open with a warning, the command
protocol is the real authority); in-flight/timeout/failure feedback; navigation lock during
active sessions; auto-open report on finish. The **headset panel** (`VrControls`) sits beside
the biometric controls but runs on its own vocabulary and feed: everything it renders comes
from `live/{id}/vr` — optimistic state is deliberately absent, because a "playing" flag held
console-side survives a disconnect and lies about a headset that stopped minutes ago.
Controls disable while `.info/connected` is false rather than queueing presses that Unity's
staleness rule already guarantees will be refused.

**5.9.5 Security and access control.** Auth flow; sign-out with confirmation and full
clinical-state teardown driven by the auth observer (covers revoked/expired sessions, not
just the button); identity reveal-on-demand and never cached across patients; friendly error
mapping; CSP summary.

**5.9.6 UX.** Stage-guided flow with instructions (calibration posture guidance); notes
composer always reachable, stamped with the session clock; warnings that state consequences
("the phone keeps recording — signing out only stops you watching"); held-alert and
uncertainty communication.

**5.9.7 Functional components.** Screen inventory: SignIn, PatientList (+ AddPatientDialog
with optional identity), PatientDetail (clinical / notes / identity / history), Live
(setup stages + dashboard + `VrControls` headset panel), SessionDetail (report). Map each to
its store (`authStore`, `clinicStore`, `liveStore`, `notesStore`, `vrStore`) and ports —
`vrStore` is a good worked example of the pattern: `VrGateway` port, `RtdbVrGateway` adapter,
per-console device id in `localStorage` (the headset is physically with the machine, not with
the therapist's account).

## 5.10 Data Layer Configuration

**5.10.1 Firestore.** Collection schema from `docs/DATA_MODEL.md` §3 — `therapists` (doc id =
auth uid, so rules compare without a lookup; `activeSessionId` as the binding field;
`deviceId` as the presence pointer), `patients` (top-level, `therapistId` reference — the
transfer argument; `identity/profile` subdocument), `sessions` (+ `sampleChunks`, `alerts`,
`events`, `notes`), including the Phase-5 additions: `baselineMoving` (same shape as
`baseline`) and `motionCalibration` (`mFloorG`, `stillG`, `movingG`, `artefactPercent`).

**5.10.2 RTDB.** The nodes and their lifecycles: `live/{sessionId}` (with its `vr` child —
the headset's batched self-report at ≤ 2 writes/s: `appState`, `currentFloor`, `inElevator`,
`batteryPercent`), `commands/{sessionId}` (shared by two consumers, told apart by `target`),
`presence/{deviceId}` (phone *and* headset, distinguished by `deviceType`), `sessionIndex`
(the ownership mirror), and `vrLink/{vrDeviceId}` (the headset's attachment pointer — an idle
headset listens to its own node and re-attaches within seconds of it changing).
Overwrite-don't-append with the bandwidth argument; `calibrationSecondsRemaining` as the only
progress signal in the longest wait; the mirror's existence proof (RTDB rules cannot read
Firestore) and its maintenance (`active` re-asserted per phase change; console, phone and the
VR attach path all write the same mirror shape, first-writer-wins — and the attach order is
load-bearing: index before link, or the headset attaches and has every write refused).

**5.10.3 Rules.** Firestore: per-therapist authorisation on every path; immutable
`therapistId` from clients (transfer is a Cloud Function); identity subcollection guarded by
an ownership `get()` — and its consequence, discovered in implementation: batched
patient+identity creation is impossible because rules evaluate against pre-batch state, so
creation is sequential with honest partial-failure reporting. RTDB: `sessionIndex` as the
authorisation root for `live` and `commands`; presence keyed by device with no
branch-enumeration (a console cannot list the deployment's devices — phone ids arrive via the
therapist document, headset ids are typed in from the device's own overlay); the `vrLink`
block (a therapist reads/writes their own device links; an *unlinked* node is readable by any
authenticated therapist, so a headset can listen before it is first claimed). Governance
caveat worth admitting: rules are documented in the design doc and deployed via console —
committing them as deployable files is listed future work.

## 5.11 VR Application

Implemented and verified end-to-end (Unity Editor against the live database, 2026-08-17).
Suggested subsection split:

**5.11.1 Role and scenario.** An acrophobia exposure environment: a 21-level tower (floors
0–20) with an elevator, driven entirely from the console. The headset is the fourth node of
the topology and obeys the same mediation rule as everything else — it never talks to the
desktop or the phone, only to Firebase (Unity SDK), consuming commands where `target: "VR"`
and publishing its own state back. Stimulus intensity *is* the floor: the therapist raises or
lowers exposure by teleporting the patient one level at a time, which maps directly onto the
alert system's `DECREASE_INTENSITY` suggested action.

**5.11.2 Command contract and safety rules.** The headset's vocabulary (`domain/vr.ts`):
`START / STOP / PAUSE / RESUME / TELEPORT{floor}`. Four names are shared with the phone's
vocabulary and none are the same commands — a VR `START` starts the *scene*, not the
recording — which is why the two are separate TypeScript types over a generic
`CommandRecord<T>` rather than one union told apart by a field; the `target` discriminator
exists only in the transport adapter. Three rules worth a page each:

- **Staleness (`skipped_stale`):** Unity refuses any command whose `issuedAt` is over 60 s old
  at receipt — a patient-safety rule (a delayed "teleport to floor 12" executing after a
  reconnect is exactly what must never happen). Consequences ripple back into the console:
  `issuedAt` is always a server timestamp, controls disable while `.info/connected` is false
  (a press queued offline is a command that has already failed), and a skipped command is
  surfaced as "not executed", never silently retried.
- **Dedup:** Unity persists completed/skipped command keys on-device, so a restarted headset
  never re-executes history. One press = one push = one new key; command entries are never
  rewritten.
- **No state flags, events only:** the console renders exclusively what the headset publishes
  on `live/{sessionId}/vr` (`appState`, `currentFloor`, `inElevator`, `batteryPercent`,
  batched ≤ 2 writes/s). Optimistic state is deliberately absent — a console-held "playing"
  flag survives a disconnect and lies about a headset that stopped minutes ago. Teleports are
  **absolute** floors computed from the headset's own reported floor and clamped before
  sending; Unity has no notion of a relative move.

**5.11.3 Attachment and console integration.** `vrLink/{vrDeviceId}` is the attachment
pointer: an idle headset listens to its own node and re-attaches within seconds of it
changing. The device id comes from the headset's idle overlay and is entered once per console
(`vrStore`, persisted in `localStorage` — the headset belongs to the room, not to a therapist
account; there is deliberately no discovery, because the presence rules forbid enumerating
devices). Attach order is load-bearing and encoded in `RtdbVrGateway.attach`: `sessionIndex`
first — the rules on `commands` and `live` authorise against it — then the link; reversed,
the headset attaches and has every write refused. Presence reuses the phone's mechanism
(`onDisconnect`, per-device node) with a `deviceType` discriminator. Console side follows the
standard port/adapter pattern: `VrGateway` port, `RtdbVrGateway` adapter, `vrStore` view
model, `VrControls` panel with per-command delivery receipts (acknowledged → completed /
skipped_stale / error, plus the timeout verdict).

**5.11.4 Validation and remaining gaps.** Verified end-to-end 2026-08-17: each button
produces a command that gains `acknowledgedAt` then `completedAt` within ~1 s; the panel's
state follows `live/{id}/vr`, not the last press; killing the headset's network flips
presence offline server-side; clamping makes +floor at the top and −floor at 0 no-ops.
Honest scoping for the record: the headset's floor is live telemetry — it is **not yet
persisted into the durable session record**, so post-hoc per-floor physiological analysis
(anxiety vs. exposure level, the per-scene efficacy question) still requires writing the
floor trace into Firestore alongside the biometric chunks. That is now a small, well-defined
step rather than an open design problem, and belongs in future work with the H10 pilot.

---

## Measured results to distribute across the chapter (single source list)

| Result | Value | Where |
|---|---|---|
| Gravity reference (3 orientations) | 4141 counts, ±1.25 % | 5.6.2 |
| PPG–accel alignment | sample-exact, 50/50 over 1962 ms | 5.6.2 |
| Still-wrist noise | ~0.004–0.006 g, p95 ≈ 0.01 g | 5.6.2 / 5.7.3 |
| Detection-failure knee (staircase) | consistency collapse 0.14–0.17 g | 5.6.4 |
| Still windows below alert gate | 51 % → 15–16 % (Malik) | 5.6.4 |
| Baseline repeatability | +111 % drift → ±10 % (windowed median) | 5.7.2 |
| Orthostatic artefact figure | +40 % / +123 % (gentle movement) | 5.7.3 |
| False alerts, arm-waving | 12 (peak HIGH) → 0 | 5.6.5 |
| Wrist cadence of a casual walk | 0.78 Hz (stride, not step) | 5.6.4 |
| Mixed still/walk session | 285 s, 126 samples, 0 false alerts | 5.6.5 |
| VR command round trip | ack → completed within ~1 s, end-to-end 2026-08-17 | 5.11.4 |
| True positive, seated stressor (new fusion/anchors) | 2 ELEVATED alerts, peak index 0.325 (predicted 0.29–0.33) | 5.6.5 / eval |
| False-alarm re-run, arm-waving @ up to 0.88 g | 0 motion-induced alerts; index ≤ 0.117, confidence ~0.01 during waving | 5.6.5 / eval |
| False-alarm re-run, still/walk | 0 alerts during walking; every observed alert coincided with a contemporaneous anxiety annotation | 5.6.5 / eval |
| Phase B artefact figure under final protocol | +17 % (vs +40 %/+123 % under coached-calm captures) | 5.7.3 |
| Anchors/priors validation status | 0.20/0.40 and 0.7/0.3 validated 2026-09-03; provisional label lifted | 5.6.5 |

## Requirements traceability (backbone for the validation chapter)

Requirement → mechanism → how to verify. Fill in FR/NFR numbers once 5.1/5.2 freeze.

| Requirement (description) | Satisfied by | Verification |
|---|---|---|
| No silent failure | command protocol (pending→ack→completed/failed), friendly refused-read errors, add-patient partial-failure report | inspection + observed on hardware |
| Degradation without motion source | `MotionWeights.TRUSTED` fallback; motion subordinate to PPG in `startSession` | unit test + inspection |
| Bounded waits on peers | 8 s channel-open timeout (`ChannelWriter.open`) | observed (deadlock case then timeout case) |
| Transient connectivity tolerance | Firestore offline queue; notes written at entry | inspection |
| Therapist is the control loop | no autonomous command path exists; alerts carry suggestions only | inspection |
| Uncertainty preserved, never invented | reject-don't-interpolate (Malik), no optimistic VR state, `held` flag persisted | unit tests + inspection |
| Err toward inaction under bad data | alert raise/clear asymmetry (`holdThrough`) | unit tests |
| Fixed in-session parameters | evaluator/estimator/config built once in `startSession`; no mutation path or UI | inspection |
| GDPR Art. 9 separation | `identity/profile` subdocument; reveal-on-demand; EU region | inspection |
| Rules-enforced authorisation | per-`therapistId` rules; immutable owner; no device enumeration | rules review (+ observed refusals) |
| No remote code in console | CSP; `forceWebSockets()` | inspection + the CSP incident |
| 1 Hz, constant footprint | overwrite-in-place live node; 30 s chunks (60 vs 1800 writes) | measured (104 samples/221 s etc.) |
| Bounded alert latency | 30 s window + 3-of-5 persistence | derived + jump-scare observation |
| Stage-gated honest controls | `SessionActions` per stage; `commandAvailability` reasons | inspection |
| Zero patient interaction | patients are records; watch display read-only | inspection |
| Pure, tested analysis | `domain/analysis` has no Android imports; 103 mobile + 17 wear unit tests | test run |
| No nominal sensor characteristics | effective-Hz derivation; measured gravity reference (4141) | measured, 3 orientations |
| Screen-off acquisition (partial) | health-type FGS on watch, connectedDevice FGS + battery exemption on phone, 2 s flush | **partially verified** — screen-off not explicitly tested; `BODY_SENSORS_BACKGROUND` denied |
| Unattended phone recovery | `START_STICKY`, `BootReceiver`, auth restore; first-unlock limit stated in the FR | inspection (reboot test recommended) |
| Command delivery/outcome visible | per-command receipts incl. timeout verdict and `skipped_stale` | observed on hardware |
| Stale-command refusal | Unity 60 s staleness rule; console server timestamps + offline-disable | verified end-to-end 2026-08-17 |

## Claims discipline — validated vs open

**Demonstrated on hardware:** alignment; weight behaviour under still/gesture/walk; both
artifact filters; two-phase calibration and repeatability; activity matching (0 alerts across
posture change); cadence detection incl. ambiguity guard; false-positive suppression; the VR
command round trip with staleness/dedup semantics and live headset telemetry.

**Not demonstrated (state as such):** true-positive detection under a genuine sustained
stressor; absolute HRV accuracy (Polar H10 ground-truth pilot is designed, not run);
screen-off sensor delivery (`BODY_SENSORS_BACKGROUND`); watch keep-alive between sessions;
persistence of the floor trace into the durable record (per-floor efficacy analysis); a full
session with headset, watch and biometrics running together on a real patient scenario.
Presenting these as scoped future work is stronger than silence.

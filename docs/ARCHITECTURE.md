# VRET Biometric Monitoring System — Technical Architecture

**Virtual Reality Exposure Therapy with real-time physiological monitoring**

This document describes the system as it is actually implemented. Sections marked
**[PLANNED]** describe designed-but-unbuilt work; everything else exists in the repository and
is covered by tests.

Each section is given twice: first in precise technical terms, then under **In plain terms** as
a non-specialist explanation of the same material.

---

## 1. Purpose and clinical premise

### Technical

The system monitors autonomic nervous system activity in a patient undergoing virtual reality
exposure therapy, and surfaces threshold breaches to a supervising therapist in real time.
Physiological state is inferred from heart rate variability (HRV) — the beat-to-beat variation
in cardiac interval — which is modulated by the balance between parasympathetic ("rest") and
sympathetic ("fight or flight") branches of the autonomic nervous system.

Acute stress produces sympathetic activation and vagal withdrawal, which manifests as:

- a **fall** in RMSSD (root mean square of successive differences), the primary short-term HRV
  measure
- a **fall** in pNN50 (proportion of successive intervals differing by more than 50 ms)
- a **rise** in heart rate

The system is explicitly **not** a diagnostic device. It produces decision support: it tells
the therapist which measure moved, by how much relative to that patient's own resting state,
and what interventions are available.

### In plain terms

When you get stressed, your heart doesn't just beat faster — it also beats more *regularly*.
A relaxed heart speeds up and slows down constantly in tiny amounts; a stressed heart locks
into a steady, rapid rhythm. That loss of natural variation is a reliable, measurable sign of
stress, and it appears before a patient would necessarily say they feel anxious.

This system watches that variation during a VR therapy session and warns the therapist when it
drops sharply, so they can ease off before the patient becomes overwhelmed. It doesn't diagnose
anything. It's an instrument that says "this number moved a lot, here's what you can do".

---

## 2. Why the baseline is calibrated per session

### Technical

Resting HRV varies by an order of magnitude across individuals. A conditioned endurance athlete
may present a resting RMSSD near 80 ms; a sedentary or chronically anxious patient may present
25 ms. Both figures are normal *for that person*. A fixed population threshold is therefore
uninformative: it would fire continuously for one patient and never for the other.

Every threshold in this system is expressed as a **proportional offset from a baseline measured
at the start of that session**, from that patient, on that day. The baseline is derived from a
two-minute resting PPG capture performed before the exposure begins (§3 explains why PPG rather
than ECG).

This is enforced structurally, not by convention: `startSession()` returns early and reports an
error unless a `CalibrationProfile` exists, so no alert can be evaluated against a threshold
that was not derived from that session's calibration.

A regression test pins the consequence — given baselines of 80 ms and 25 ms, an identical
reading of 30 ms classifies as `HIGH` for the first patient and `NONE` for the second.

### In plain terms

Two people can both be perfectly healthy while having wildly different "normal" readings — the
same way a resting pulse of 45 is normal for a marathon runner and alarming for someone else.
So the app measures each patient's own resting state at the start of every session and judges
everything against that, rather than against a textbook number.

That's why every session begins with a two-minute resting measurement before the VR starts.
Without it, the app refuses to start a session at all — because it would have nothing meaningful
to compare against.

---

## 3. Signal selection: PPG for both baseline and session

### Technical

**PPG (`PPG_GREEN`, 25 Hz) is the sole measurement source**, used for both the resting baseline
and continuous monitoring. This was not the original design, and the reasoning behind the change
is the more important part.

#### Why not ECG

`ECG_ON_DEMAND` was the intended baseline source: at 500 Hz the QRS complex gives R-peak
localisation accurate to roughly one sample (2 ms), where PPG at 25 Hz gives 40 ms. Its
documented constraints already ruled it out *during* a session:

| Constraint | Consequence |
|---|---|
| On-demand only, ~30 s maximum | Cannot run for a whole session |
| Requires a foreground app | Cannot run from a background service |
| Cannot run alongside a continuous tracker | Must be strictly sequential with PPG |
| Requires finger contact on the crown | Patient must be stationary, two hands occupied |

The last row is decisive: a patient in a VR headset cannot hold a finger on the watch crown.

On this hardware it proved unusable for the baseline too. With every permission granted and
developer mode enabled, the tracker starts and streams 15,000 samples over 30 s, but:

- `LEAD_OFF` reports `-1` on **every** packet — the electrode circuit never closes
- the waveform is flat (a 30 s recording varying by ±0.1 around 152.5) or railed at ±745.259
- R-peak detection finds 0–2 peaks in 15,000 samples

Galaxy Watch ECG is a regulated medical feature gated behind the Samsung Health Monitor app
with account and region verification. Without that provisioning the electrode hardware appears
to remain inactive even though the SDK hands out a tracker and streams samples.

#### Why using ECG for the baseline would have been wrong anyway

This is the substantive point, and it holds independently of the hardware failure.

PPG-derived RMSSD is **systematically higher** than ECG-derived RMSSD for the same person,
because of the coarser sampling and the broader, softer pulse peak. Measured here: PPG reports
~78 ms where the watch's own inter-beat intervals imply ~47 ms, a factor of about 1.7.

An ECG baseline combined with PPG monitoring would therefore compare two differently-scaled
measurements. With a true resting RMSSD of 30 ms, ECG would record ~30 and PPG would report ~65
during the session. The anxiety index

```
(baseline − current) / baseline  =  (30 − 65) / 30  =  −1.17
```

is negative and clamps to zero — a **calm reading no matter how stressed the patient becomes**.
The alerting would fail silently in the most dangerous possible direction.

Using PPG for both puts the same bias on both sides of the comparison, where it cancels: a
consistent scale factor has no effect on a ratio. **Method consistency between baseline and
monitoring matters more than the absolute accuracy of either.**

The consequence is that absolute HRV values from this system are not comparable to published
ECG-derived figures, only to each other. For detecting *change within a session* — which is what
the system does — that is sufficient.

#### Supporting signals

**Heart rate (`HEART_RATE_CONTINUOUS`)** — the watch's firmware also emits a heart rate and
validated inter-beat intervals. Retained as an **independent cross-check** computed by different
means, displayed alongside the PPG figure and never substituted for it. It is what revealed the
1.7× scale difference above.

**Raw PPG waveform** — streamed and displayed so the therapist sees the signal the numbers come
from, not just the numbers.

### In plain terms

The watch has two ways to measure your heartbeat, and we ended up using only one.

The **ECG** is the accurate one — the same kind of measurement a hospital uses, reading the
heart's electrical signal. But it needs a finger pressed on the watch's crown, which is
impossible while wearing a VR headset. And on this watch it never worked at all: Samsung locks
the ECG hardware behind their own medical app, so our recordings came back as flat lines.

The **optical sensor** shines a green light into your wrist and watches the blood flow. Less
precise, but it works continuously while you move, and it works reliably.

Here's the part worth understanding, because it turns out ECG wouldn't have been right even if
it had worked. **The two sensors don't produce the same numbers for the same heart.** The
optical sensor consistently reports a larger figure than the ECG — about 1.7 times larger, in
our measurements.

Now imagine measuring the patient's resting state with the accurate sensor and then monitoring
them with the optical one. Their resting reading would be 30, and during the session — while
calm — the optical sensor would read 65. The system compares the two and concludes the patient
is *more* relaxed than at rest. It would report calm no matter how distressed they actually
became. A silent failure, in the worst possible direction.

Using the same sensor for both means the difference cancels out. It's like weighing yourself
before and after on the same scale: even if the scale reads two kilos heavy, the *change* is
still correct. Consistency matters more than accuracy here.

The trade-off: our HRV numbers can't be compared against published clinical figures, only
against each other. Since the whole point is spotting change *within* a session, that's fine.

---

## 3a. Samsung platform gates

### Technical

Reading any sensor through the Samsung Health Sensor SDK requires clearing **two independent
gates**, in order. Both fail silently or misleadingly, and each was diagnosed only from the
error code the other did *not* produce.

#### Gate 1 — per-sensor runtime permissions

`BODY_SENSORS` covers every tracker **only while `targetSdk` is 35 or lower**. This app targets
36, where each sensor family requires its own permission:

| Sensor | Permission |
|---|---|
| Heart rate | `android.permission.health.READ_HEART_RATE` |
| PPG | `android.permission.health.READ_OXYGEN_SATURATION` |
| ECG | `com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA` |

With only `BODY_SENSORS` granted, every tracker returns `PERMISSION_ERROR` — while
`dumpsys package` still reports `BODY_SENSORS: granted=true`, which makes the cause
actively misleading. `dumpsys sensorservice` is what resolves it, listing the permission each
sensor actually requires.

A second subtlety: permissions granted via `adb shell pm grant` lack the `USER_SET` flag that a
real permission dialog sets. Both routes were tested here and both worked, but the distinction
is worth knowing when a permission appears granted yet behaves as though it is not.

#### Gate 2 — app verification

Once permissions are correct, an unregistered app receives **`SDK_POLICY_ERROR`**, not
`PERMISSION_ERROR`. Samsung provisions SDK access per application, keyed to package name and
SHA-256 signing certificate, under a partner agreement.

For development this is bypassed with **Health Platform developer mode**: on the watch,
*Settings → Apps → Health Platform*, then tap the "Health Platform" title about ten times until
`[Dev mode]` appears. Public distribution requires the real registration.

**The two error codes are the diagnostic.** `PERMISSION_ERROR` means gate 1;
`SDK_POLICY_ERROR` means gate 2. `SensorError` models them separately for exactly this reason —
collapsing them into one "sensor failed" state would have made this undiagnosable.

#### Data batching

The heart rate tracker withholds inter-beat intervals while the watch dozes, releasing them in
bursts — measured at up to 54 intervals after a 52-second silence. No data is lost, but a
therapist cannot wait a minute to see a patient's state. `HealthTracker.flush()` is called every
2 seconds during a session, which reduced the interval to roughly 12 seconds. Some batching
remains outside application control.

### In plain terms

Getting any sensor reading out of a Samsung watch means passing two separate checks, and both
fail in confusing ways.

**First, permissions.** Newer Android versions replaced the single "body sensors" permission
with a separate one per sensor. Ours asked for the old one, which the system happily granted —
and then every sensor refused to work. The system reported the permission as granted the whole
time, which is what made it so hard to see.

**Second, Samsung's own approval.** Samsung only lets registered apps read these sensors; you
submit your app's identity and they authorise it. Until then everything is refused. There's a
hidden developer mode for testing — you tap the "Health Platform" title ten times on the watch,
which feels like a cheat code but is Samsung's documented method.

The useful detail: the two failures produce **different error codes**. Our code keeps them
separate, so the error message itself told us which gate we were stuck at. Had we lumped them
together as "sensor error", we'd have been guessing.

One more quirk: the watch saves up heartbeat measurements while it's asleep and delivers them in
a batch up to a minute later. Nothing is lost, but a therapist watching live needs them now, so
the app explicitly asks the sensor to hand over what it's holding every couple of seconds.

---

## 4. System topology

### Technical

Four components, three of which exist today.

```
┌──────────────────┐   Wearable Data Layer   ┌──────────────────┐
│  Galaxy Watch    │  ──────────────────────▶│   Android Phone  │
│  (wear module)   │◀──────────────────────  │  (mobile module) │
│                  │   Bluetooth / BLE       │                  │
│ • Samsung Health │                         │ • R-peak detect  │
│   Sensor SDK     │                         │ • Beat detection │
│ • Sensor capture │                         │ • HRV metrics    │
│ • Transport only │                         │ • Baseline       │
└──────────────────┘                         │ • Alert logic    │
                                             │ • Session record │
                                             └────────┬─────────┘
                                                      │ [PLANNED]
                                                      │ Firebase RTDB
                                                      ▼
                                    ┌──────────────────────────────┐
                                    │  Electron Desktop (therapist)│
                                    │  • Live charts               │
                                    │  • Alerts + actions          │
                                    │  • Session reports           │
                                    └──────────────┬───────────────┘
                                                   │ [PLANNED]
                                                   ▼
                                          ┌──────────────────┐
                                          │  Unity VR app    │
                                          │  • Intensity cmds│
                                          └──────────────────┘
```

**Division of responsibility is deliberate.** The watch performs *no analysis whatsoever*. It
captures sensor data, serialises it, and transmits it. All interpretation — R-peak detection,
HRV computation, baseline derivation, threshold evaluation — happens on the phone. Rationale:

1. The watch has a small CPU and a small battery; continuous signal processing would compromise
   session endurance.
2. Buffering minutes of waveform in watch memory to analyse it serves no purpose when the phone
   must receive it anyway.
3. Analysis logic on the phone is testable on the JVM without any hardware.

Both Android modules share the `applicationId` `com.iarinaihos.vret`, which Wear OS requires in
order to recognise them as a paired application.

### In plain terms

There are three programs today and two more planned.

The **watch app** is deliberately simple. It reads the sensors and sends the raw numbers to the
phone. It doesn't calculate anything — no averages, no stress scores, nothing. That keeps the
watch's battery alive and means all the complicated maths lives in one place.

The **phone app** does all the thinking. It receives the raw signal, finds the individual
heartbeats in it, calculates the variability, compares everything to the patient's baseline, and
decides whether to raise an alert.

The **desktop app** (not built yet) is what the therapist actually looks at during a session —
live graphs and alerts, with buttons to pause or stop.

The **VR application** (not built yet) receives instructions to make the virtual environment
less intense.

---

## 5. Communication: watch ↔ phone

### Technical

Communication uses the **Google Wearable Data Layer API**, which operates over the
Bluetooth/BLE link between a paired watch and phone. Two transports are used, chosen per
message according to size and delivery semantics.

**Device discovery** uses `CapabilityClient`. Each app declares a capability string in
`res/values/wear.xml`:

- watch declares `vret_watch_app`
- phone declares `vret_phone_app`

Each side resolves the other's node ID by querying for the counterpart capability with
`FILTER_REACHABLE`. There is no hardcoded addressing.

**`MessageClient`** — small, discrete, fire-and-forget payloads. Capped at approximately
**100 KB** per message.

**`ChannelClient`** — a byte stream, unbounded in size. Used for continuous waveform data,
formatted as newline-delimited JSON: one packet per line, read on the phone with a
`BufferedReader`.

#### Path table

| Path | Transport | Direction | Payload |
|---|---|---|---|
| `/cmd` | Message | phone → watch | `CALIBRATE`, `START`, `PAUSE`, `RESUME`, `STOP` |
| `/ecg` | **Channel** | watch → phone | `EcgPacket` — raw waveform, calibration only |
| `/ppg` | **Channel** | watch → phone | `PpgPacket` — raw waveform, session only |
| `/hr` | Message | watch → phone | `HrPacket` — heart rate + validated IBIs |
| `/calibration` | Message | watch → phone | `CalibrationSummary` — capture completion |
| `/state` | Message | watch → phone | Watch session state |
| `/sensor_error` | Message | watch → phone | Sensor fault code and description |

#### Why waveforms use a channel rather than a message

A two-minute PPG baseline is ~3,000 samples, and a 30-minute session is ~45,000 — well past what
a single message can carry, and unbounded in the session case. The `/ecg` path made this even
starker: 30 s × 500 Hz = **15,000 float samples**, roughly **120 KB** as JSON, exceeding the
`MessageClient` limit of ~100 KB outright. The transfer would simply fail.

Streaming over a channel also means samples arrive *during* capture rather than in one block at
the end, so the therapist watches the waveform build up live.

#### Serialisation

`kotlinx.serialization` with `encodeDefaults = true` on the watch — default-valued fields such
as `leadOff` and the status arrays must be transmitted explicitly, or the phone could not
distinguish "contact good" from "not reported". The phone decodes with
`ignoreUnknownKeys = true`, so a newer watch build can add fields without breaking an older
phone build.

The two modules declare their packet types **separately** and share no code. This is a
deliberate trade-off (module independence over DRY) and it means the wire contract is enforced
only by tests — `WireFormatTest` asserts the exact JSON field names the phone parses.

### In plain terms

The watch and phone talk over Bluetooth using Google's standard system for wearables. They find
each other by advertising a name — the watch says "I'm the VRET watch app", the phone says "I'm
the VRET phone app" — rather than by any fixed address, so pairing survives changing devices.

There are two ways to send data, and the choice matters. **Messages** are like text messages:
small, quick, self-contained. **Channels** are like a phone call: an open pipe you can pour
data through continuously.

Short instructions ("start", "pause") go as messages. The continuous pulse waveform goes through
a channel, because it's far too big — a single message can only carry about 100 KB, and a
half-hour session produces tens of thousands of readings. Using an open pipe also means the
therapist sees the signal appear live rather than waiting for the whole recording.

One consequence of the two apps being built separately: they each describe the data format in
their own code. If someone renames a field in one and not the other, the apps stop
understanding each other — silently. So there's a test whose only job is to check the two
descriptions still match.

---

## 6. End-to-end data flow

### Technical

#### Phase 1 — Calibration

Calibration reuses the session's own PPG stream rather than a dedicated command, so the watch
needs no separate calibration mode. Only the phone's interpretation differs.

```
Therapist presses "Start calibration" (desktop console — see DESKTOP_ARCHITECTURE.md)
   │
   ├─▶ phone: resolve watch node via CapabilityClient
   ├─▶ phone: clears the replayed calibration state
   ├─▶ phone: MessageClient → /cmd "START"
   │
   ▼
watch: WearCommandListenerService receives command
   ├─▶ brings MainActivity forward — required twice over: only a visible component
   │      may start a foreground service, and that service is what keeps the sensors
   │      alive once the screen sleeps
   │      ⚠ a background activity launch is BLOCKED SILENTLY on modern Android, so
   │        the activity reports its own visibility and a full screen intent
   │        notification is posted whenever it is not already in front (see below)
   ├─▶ MainActivity starts SensorForegroundService (type: health)
   ├─▶ connects to Health Tracking Service, awaits ConnectionListener
   ├─▶ opens /ppg channel to phone
   ├─▶ subscribes to the PPG flow BEFORE starting the tracker
   │      (the buffered SharedFlow drops emissions with no subscriber)
   ├─▶ starts PPG_GREEN + HEART_RATE_CONTINUOUS
   └─▶ emits PpgPacket batches → /ppg channel, HrPacket → /hr message
   │
   ▼
phone: accumulates green-channel samples for 120 s
   ├─▶ derives the effective sampling rate from real packet timestamps
   ├─▶ PpgBeatDetector.detect(...) → RR intervals
   ├─▶ quality gate (§7.6): rejects on too few intervals, inconsistent
   │      detection, or implausible resting values
   ├─▶ HrvMetrics → CalibrationProfile
   ├─▶ MessageClient → /cmd "STOP"
   └─▶ phase = READY, or ERROR if the gate rejected the recording
```

The capture is 120 s rather than the 30 s an ECG baseline needed, because PPG samples at 25 Hz
instead of 500 Hz and requires more beats for RMSSD to settle.

#### Waking the watch — a platform trap worth naming

Every sensor command needs the watch's activity in front, and the obvious implementation of
that is wrong in a way that leaves no trace:

```kotlin
val launched = runCatching { startActivity(intent) }.isSuccess
if (launched) return          // ← always taken
```

**Android does not throw when it blocks a background activity launch.** It logs the refusal and
returns normally, so `runCatching` reports success whatever happened, and any fallback behind
that check is unreachable code. The symptom was a watch that obeyed commands whenever its screen
happened to be awake and ignored them completely once it slept — which reads as an intermittent
Bluetooth fault rather than a logic error, and cost real time to find.

There is no API to ask afterwards whether the launch worked. The activity therefore reports its
own visibility (`MainActivity.isVisible`, set in `onResume`/`onPause`), the service posts a
full screen intent notification whenever it is not already in front, and the activity cancels
that notification when it arrives by either route.

This matters beyond the bug: with the therapist never touching either device, the watch waking
itself is the only path from a command to a running sensor.

#### Phase 2 — Session

```
Therapist presses "Start session" (phone)
   │
   ├─▶ phone: refuses unless a CalibrationProfile exists
   ├─▶ phone: builds AlertEvaluator from that profile
   ├─▶ phone: builds SessionSummaryBuilder
   ├─▶ phone: MessageClient → /cmd "START"
   │
   ▼
watch: already streaming from calibration, or restarts the trackers
   ├─▶ MainActivity starts SensorForegroundService (survives screen-off)
   ├─▶ opens /ppg channel
   ├─▶ subscribes to flows, then starts PPG_GREEN + HEART_RATE_CONTINUOUS
   ├─▶ PpgPacket batches → /ppg channel (25 Hz)
   ├─▶ HrPacket → /hr message
   └─▶ flush() every 2 s, or the HR tracker withholds intervals for up to a minute
   │
   ▼
phone: two concurrent consumers
   ├─▶ PPG collector: appends to a 30 s PpgWindow (mutex-guarded)
   └─▶ analysis loop, once per second:
          ├─ snapshot window, derive effective sampling rate from real timestamps
          ├─ PpgBeatDetector.detect → RR intervals + signal quality
          ├─ HrvMetrics → RMSSD, SDNN, pNN50, mean RR, HR, anxiety index
          ├─ AlertEvaluator.evaluate → alerts (hysteresis + quality gating)
          ├─ SessionSummaryBuilder.addSample / addAlert
          └─ publish BiometricSample + Alert to UI flows
```

#### Phase 3 — Stop

```
Therapist presses "Stop"
   ├─▶ /cmd "STOP" → watch stops trackers, stops foreground service
   ├─▶ phone: SessionSummaryBuilder.build() → SessionSummary
   └─▶ phase = STOPPED, report rendered
```

### In plain terms

**Calibrating.** The therapist presses a button on the phone. The phone finds the watch over
Bluetooth and tells it to start measuring. The watch briefly wakes its screen — it has to be
visible for a moment to start the background service that keeps the sensors running — then
records two minutes of pulse data from the wrist. The patient just sits still; nothing needs to
be held or touched, and the screen can go dark straight away.

When it finishes, the phone analyses the recording: it finds every individual heartbeat, measures
the gaps between them, and calculates the patient's resting numbers. Then it checks its own work
— if the number of heartbeats it found doesn't match the pulse rate those gaps imply, it knows
it missed beats and **throws the whole recording away** rather than producing a baseline it
can't stand behind. Otherwise the therapist sees the results and a "Start session" button
appears.

**Running the session.** The watch keeps streaming from the same optical sensor — the baseline
and the session deliberately use the same measurement, so any bias in it cancels out when they
are compared. The phone collects the last 30 seconds of signal in a rolling buffer and, once per
second, works out the current heart rate and variability from it, compares against the baseline,
and raises alerts if anything has moved too far. Everything is also accumulated into a session
record as it goes.

**Stopping.** The watch shuts its sensors down, and the phone finalises the report — which is
ready instantly, because it was being assembled throughout rather than computed at the end.

---

## 7. Signal processing

### Technical

#### 7.1 ECG R-peak detection — Pan-Tompkins *(implemented, currently unused)*

Implemented and tested in `PanTompkins.kt`, but not exercised in the current configuration
because ECG is unavailable on this hardware (§3). Retained because it is correct, covered by
tests, and would be the preferred baseline path on a device where ECG is provisioned — provided
the session were measured the same way. Stages:

| Stage | Parameters | Purpose |
|---|---|---|
| Band-pass | 5–15 Hz, zero-phase (`filtfilt`) | Isolates QRS energy; removes baseline wander and muscle noise |
| Derivative | 5-point | Emphasises the steep QRS slope over slower P and T waves |
| Squaring | — | Rectifies and amplifies large deflections |
| Moving-window integration | 150 ms | Produces one broad peak per QRS complex |
| Adaptive threshold | SPKI/NPKI, 0.25 fraction, 0.125 weight | Tracks drifting amplitude |
| Refractory period | 200 ms | Physiologically impossible to beat faster |

Filtering is applied **forwards then backwards** (`filtfilt`), which cancels phase distortion —
peaks remain aligned with the beats that produced them.

The adaptive threshold maintains running estimates of signal peak (SPKI) and noise peak (NPKI),
initialised from the first 2 seconds. Candidates above threshold raise the signal estimate;
those below raise the noise estimate. **This is what makes detection survive amplitude drift**,
which occurs whenever the patient shifts finger pressure — a fixed threshold fails immediately.

Integration delays peaks by a constant amount, which cancels in the *interval* between
consecutive peaks. Since HRV depends only on intervals, no delay compensation is required.

#### 7.2 PPG beat detection

Implemented in `PpgBeatDetector.kt`. PPG demands different handling from ECG:

| Problem | Solution |
|---|---|
| DC offset > 1,500,000 counts | Mean subtraction **before** filtering |
| Baseline wander from movement | Band-pass 0.5–4 Hz (30–240 bpm) |
| Dicrotic notch (secondary pulse peak) | Band-pass + 300 ms refractory |
| Motion artefact spikes | Threshold from the **90th percentile**, not the maximum |
| Sensor-flagged bad samples | Excluded via per-sample `GREEN_STATUS` |
| 40 ms sampling grid distorting HRV | **Parabolic interpolation** of peak position |

**The DC offset issue is significant and was a real defect.** Filtering a signal riding on a
1.5-million-count offset from a zero-initialised filter state produces a startup transient
orders of magnitude larger than the pulse. Taking `max()` of the filtered signal selected that
transient, placing the threshold above every genuine beat — **zero beats detected**. Mean
subtraction plus a percentile-based threshold resolves both the cause and the symptom.

**Sub-sample peak localisation is what makes HRV viable at 25 Hz.** A sample every 40 ms means
integer peak positions quantise every beat-to-beat difference to a multiple of 40 ms. Since
RMSSD squares those differences, the quantisation swamps a genuine resting variability of
~20 ms. Measured on hardware, this produced a baseline RMSSD of **166 ms** where the true value
was nearer 20–40.

Fitting a parabola through each detected peak and its two neighbours estimates the true maximum
*between* samples. On the same recording this brought RMSSD from 166 ms to **68 ms**, and SDNN
from 132 ms to 69 ms — from physiologically impossible to plausible.

#### 7.3 Plausibility filtering

`BeatPlausibility` rejects any interval outside **300–2000 ms** (30–200 bpm). A single spurious
interval — from a missed beat or a doubled detection — dominates RMSSD, because RMSSD squares
successive differences. One artefact can move the reported figure by tens of milliseconds.

#### 7.4 HRV metrics

`HrvMetrics.kt`, over a list of RR intervals in milliseconds:

| Metric | Definition | Interpretation |
|---|---|---|
| **RMSSD** | √(mean of squared successive differences) | Short-term vagal tone; **primary stress indicator** |
| **SDNN** | Standard deviation of intervals | Overall variability |
| **pNN50** | % of successive differences > 50 ms | Parasympathetic activity |
| **Mean RR** | Arithmetic mean | Average beat interval |
| **HR** | 60000 / mean RR | Beats per minute |
| **Anxiety index** | `(baseline_RMSSD − current_RMSSD) / baseline_RMSSD`, clamped 0–1 | Fractional drop from rest |

The anxiety index is intrinsically relative, which is why the same proportional drop yields an
identical score for patients with very different absolute baselines.

#### 7.5 Sliding window

`PpgWindow` holds **30 seconds** of samples; analysis runs **once per second**.

The window length is a trade-off: RMSSD over too few beats is statistically unstable, while too
long a window smears genuine changes into an average. Thirty seconds gives roughly 35–40 beats
at typical rates.

Sample timestamps are interpolated across each packet's reported start and end, and the
**effective sampling rate is derived from those timestamps** rather than assumed. A dropped or
delayed batch therefore does not silently distort every computed interval.

> **This replaced a serious defect.** The original implementation computed RMSSD from peaks
> found within a *single packet* — approximately 3 samples spanning 40 ms — and assumed a fixed
> 40 ms sample interval. Beat-to-beat variability is not defined over 40 ms; the resulting
> figures were meaningless.

#### 7.6 Baseline quality gate

A baseline is the reference every session threshold is measured against, so **a wrong baseline
is worse than no baseline**: it produces confident, permanent, incorrect alerts. Three checks
must pass before one is stored.

| Check | Rejects |
|---|---|
| ≥ 15 plausible intervals | Recordings too short to describe a resting state |
| Detection consistency ≥ 0.80 | Missed beats |
| Physiologically plausible resting values | HR outside 35–120, RMSSD or SDNN above 200 ms |

**Detection consistency** compares the rate implied by counting beats over the recording against
the rate implied by the intervals themselves. They agree when detection is sound and diverge
sharply when beats are missed — a failure no single-metric check catches, because the *mean*
interval stays believable while the variability explodes.

Both cases below are real recordings from a Galaxy Watch:

| | Rejected | Accepted |
|---|---|---|
| Beats found | 64 in 106 s (= 36 bpm) | 116 in 106 s (= 66 bpm) |
| Rate from intervals | 63 bpm | 64 bpm |
| Consistency | **0.57** | **1.03** |
| RMSSD | **480 ms** | 78 ms |

The rejected recording missed roughly half the beats, so surviving intervals spanned two beats
each. It was accepted before this gate existed and produced **eight false HIGH alerts** in the
following session, because every genuine reading looked like an 85% collapse against a 480 ms
baseline.

On failure no profile is stored, the phase becomes `ERROR`, and the therapist is told to
re-run — rather than proceeding on a number the system cannot stand behind.

### In plain terms

**Finding heartbeats in the ECG.** The raw electrical recording contains the heartbeat plus a
lot of other things — muscle activity, electrical interference, slow drift as contact pressure
changes. The software cleans it up in stages: first it filters out everything outside the
frequency range a heartbeat occupies, then it exaggerates the sharp spike each beat produces,
then it smooths that into a single clear bump per beat.

Then it has to decide which bumps are real. Rather than using a fixed cut-off, it continuously
adjusts based on what it's been seeing — because the signal gets stronger and weaker as the
patient presses harder or softer on the sensor. A fixed cut-off would work for a few seconds and
then start missing beats. It also refuses to accept two beats closer than 200 milliseconds
apart, because a human heart physically cannot do that.

**Finding heartbeats in the optical signal** is harder. Three specific problems:

The signal sits on a huge constant value — around 1.5 million — with the actual pulse being a
tiny wobble on top. *This caused a real bug.* The filter, starting from nothing and suddenly hit
with 1.5 million, produced an enormous spike at the beginning. The code was setting its
detection threshold from the largest value it saw, which was that spike, so the threshold ended
up far above every real heartbeat and **it found nothing at all**. The fix was to subtract the
constant first, and to set the threshold from a typical high value rather than the single
largest.

Second, each pulse has a small secondary bump (blood bouncing back from the arteries). Counting
those would double the apparent heart rate and halve the reported variability — making a calm
patient look stressed.

Third, moving your wrist creates spikes far larger than any heartbeat.

**Ignoring impossible readings.** If the software thinks it found two heartbeats 4 seconds
apart, it didn't — it missed some. Such readings are discarded, because the variability
calculation squares the differences between beats, so one wrong reading can wreck the whole
result.

**Why a 30-second window.** Variability is meaningless from two heartbeats — you need enough of
them to see a pattern, so the app always looks at the last 30 seconds. Too short and the number
jumps around randomly; too long and a real change gets averaged away.

Importantly, it uses the *actual* arrival times the watch reports rather than assuming a
perfectly steady stream — because Bluetooth delivery isn't perfectly steady, and assuming it is
would distort every measurement.

---

## 8. Alerting

### Technical

#### 8.1 Threshold derivation

`AlertThresholds.fromBaseline(profile)`, all proportional to the calibrated baseline:

| Metric | Direction | ELEVATED | HIGH |
|---|---|---|---|
| RMSSD | falls under stress | −30% | −50% |
| Heart rate | rises under stress | +15% | +30% |
| pNN50 | falls under stress | −40% | −60% |
| Anxiety index | rises under stress | ≥ 0.30 | ≥ 0.50 |

The anxiety index uses absolute cut-offs because it is *already* expressed as a fractional drop
from baseline.

#### 8.2 Alert payload

```kotlin
Alert(
    timestampMs, metric, value, baseline, threshold, level,
    suggestedActions: List<TherapistAction>
)
```

`percentFromBaseline` is derived. Actions escalate with severity:

- `ELEVATED` → `DECREASE_INTENSITY`, `PAUSE_SESSION`
- `HIGH` → `STOP_SESSION`, `PAUSE_SESSION`, `DECREASE_INTENSITY`

Ordered most-severe-first at `HIGH`, so a client rendering only the leading action surfaces
stopping.

#### 8.3 Hysteresis

Without damping, a metric resting on its threshold raises an alert on every sample — once per
second. A therapist interrupted at that rate stops reading alerts, which is a safety failure
rather than a UX complaint.

Three mechanisms, in `AlertEvaluator`:

1. **Escalation is immediate.** A rise in severity always reports, regardless of timing.
2. **Sustained breaches repeat at 30 s.** Persistence is re-reported, but not continuously.
3. **De-escalation requires clearing a 10% margin.** A metric oscillating around its threshold
   does not flap between alerting and clear.

#### 8.4 Quality gating

`AlertEvaluator.evaluate()` returns immediately, without mutating any state, when
`!sample.isReliable`, where reliability requires:

- ≥ **5** RR intervals in the window, and
- ≥ **60%** of samples flagged usable by the sensor

**Sensor dropout must not be indistinguishable from a panic attack.** A window where the optical
contact was lost produces wild HRV figures that would otherwise trigger a maximum-severity
alert.

#### 8.5 Zero-baseline guard

Thresholds are proportions of the baseline. If a baseline metric calibrates to **zero**, its
thresholds collapse to zero, and for a "lower is worse" metric the test `value <= 0` is
satisfied by a reading of `0.0` — an *unchanged* value classified as `HIGH`.

This was observed in testing: a permanent false `HIGH — pNN50` alert reading
`0.0 now, baseline 0.0 (+0%)`.

Metrics carry `scalesWithBaseline`; those with a non-positive baseline are skipped entirely.
The anxiety index is exempt, having absolute cut-offs. **This is not merely a synthetic-data
artefact** — low resting variability is characteristic of exactly the anxious population this
system targets, so real patients would have triggered it.

### In plain terms

**Setting the alarm levels.** After calibration the app calculates each patient's personal
alarm thresholds — for example "warn me if this patient's variability drops 30% below their own
resting level, and warn me urgently at 50%". Everything is a percentage of *their* numbers.

**What an alert contains.** Not just "something's wrong", but: which measurement moved, what it
reads now, what this patient's resting value was, how far off that is as a percentage, and what
the therapist can do — reduce the VR intensity, pause, or stop. At the severe level, "stop" is
listed first.

**Not crying wolf.** If a reading hovers right on a threshold, a naive system would alert every
single second. A therapist buried in alerts stops reading them — which is dangerous, not just
annoying. So: things getting *worse* always alerts immediately; something staying bad is
repeated every 30 seconds rather than constantly; and an alert only clears once the reading has
recovered by a real margin, not just barely crossed back.

**Not alarming on bad signal.** If the watch loses contact with the skin, the numbers go
haywire. Those readings would look like a severe panic attack. So the app checks the signal
quality first, and if the recording isn't trustworthy it stays silent rather than raising a
false alarm.

**A bug worth recording.** Some patients — precisely the anxious ones this is built for — have
so little natural variability that one of the measurements calibrates to exactly zero. Since
thresholds are percentages, a percentage of zero is zero, and the check "is this at or below
zero?" was true even when nothing had changed. The result was a permanent false alarm that
would have taught the therapist to ignore alerts. Measurements that calibrate to zero are now
skipped entirely.

---

## 9. Session record

### Technical

`SessionSummary`, assembled live by `SessionSummaryBuilder` so it is available the instant the
session stops rather than requiring a replay. Contents:

- Start, end, duration
- The full `CalibrationProfile` it was judged against — **stored, not referenced**, so
  percentages remain interpretable if the patient is later recalibrated
- Sample count, reliable sample count, `dataCoverage`, mean signal quality
- Per-metric min / mean / max and **worst deviation in the concerning direction** (maximum for
  metrics that rise under stress, minimum for those that fall)
- Alert counts by level and by metric; the full alert list
- Time spent at each alert level
- `peakAlertLevel` — retained even after recovery

Statistics derive from **reliable samples only**; coverage is reported separately, so a
conclusion drawn from a poor recording is visibly qualified rather than silently weakened.

The type is deliberately storage-agnostic — it references no database, so persistence is a
write rather than a redesign.

### In plain terms

The app builds the session report *as the session runs*, so it's ready the moment you press
stop rather than needing to crunch through everything afterwards.

It records how long the session lasted, what the patient's baseline was, how far each
measurement strayed at its worst, how many alerts were raised and of what severity, how long
they spent in each state, and — importantly — **how much of the recording was actually
trustworthy**. If half the session had poor sensor contact, that's shown next to the findings
rather than hidden, so nobody draws firm conclusions from a bad recording.

It also keeps the worst point reached even if the patient recovered afterwards, because "they
peaked at severe and came back down" is clinically different from "they were fine at the end".

---

## 10. Live streaming to the desktop **[PLANNED]**

### Technical

Firebase Realtime Database as the single real-time backbone. The phone is the **sole writer** of
biometric data; the desktop and (later) Unity subscribe. Desktop and Unity never communicate
directly.

Rationale for the phone as system of record: it is the only component holding the complete data
set. A desktop-owned record has silent gaps whenever the desktop disconnects, is opened late, or
crashes — unacceptable for a therapy record.

#### Proposed schema

```
/activeSession/sessionId
/sessions/{id}/status                 created|calibrating|ready|active|paused|stopped
/sessions/{id}/baseline               CalibrationProfile, written once
/sessions/{id}/calibrationRr          RR intervals for the review chart
/sessions/{id}/live/waveform          OVERWRITTEN 1/s — last ~10 s of PPG
/sessions/{id}/live/sample            OVERWRITTEN 1/s — current metrics
/sessions/{id}/samples/{push}         append-only, 1/s — scrolling chart + report
/sessions/{id}/alerts/{push}          append-only
/sessions/{id}/summary                SessionSummary, written on stop
/sessions/{id}/commands/{push}        desktop → phone/Unity
```

#### The critical design decision

**Live nodes are fixed-size and overwritten; history is append-only.**

Appending waveform samples produces an ever-growing node. A desktop connecting 15 minutes into a
session would sync the entire waveform history — roughly 22,000 samples — before rendering
anything. Overwriting a fixed-size `live/` node keeps bandwidth constant regardless of session
length and makes a late join instantaneous.

#### Write rates

| Stream | Native rate | Written as | Rationale |
|---|---|---|---|
| Computed metrics | 1/s | as-is | Trivial volume |
| Alerts | sporadic | as-is | Trivial volume |
| PPG waveform | 25 Hz (~5 batches/s) | **batched to 1 write/s** | 5 writes/s is needlessly chatty |
| Calibration ECG | 500 Hz | **not live** — once at end, downsampled | 15,000 floats is bulk, not a stream |

Realtime Database is designed for small, frequently-synced JSON documents, not bulk arrays. Full
raw waveforms belong in Firebase Storage or an export path. For the therapist's review chart,
downsampling by 4 is visually indistinguishable at typical screen widths.

Latency is expected at 50–200 ms — appropriate for a human-in-the-loop display, and explicitly
**not** suitable for closed-loop control. The therapist is the control loop.

Firebase offline persistence (`setPersistenceEnabled(true)`) provides write-ahead buffering for
free: a mid-session network drop queues locally and syncs on reconnect.

The phone pipeline already publishes exactly the required flows (`ppgWaveform`, `latestSample`,
`getAlerts()`, `lastSessionSummary`), so this is an additive subscriber — no processing changes.

### In plain terms

The plan is for the phone to publish everything to a Google cloud database, and for the desktop
app to subscribe to it. The desktop never talks to the phone directly.

The reason the *phone* is in charge of the record, rather than the desktop, is that the phone is
the only one that has everything. If the therapist's laptop disconnects for two minutes, or they
open the app late, a desktop-held record would have holes in it — and you'd never know they were
there.

**The important design trick** concerns the live graph. The obvious approach — keep adding each
new piece of signal to a growing list — breaks badly: a therapist opening the app 15 minutes in
would have to download the *entire* session's waveform before seeing anything. Instead, there's
a small fixed-size slot holding just the last few seconds, which gets overwritten constantly.
It's always the same size, so it's always instant, no matter how long the session has run. The
full history is kept separately for charts and the report.

There's also a limit on how chatty to be. The signal arrives 25 times a second, but sending 25
separate updates per second is wasteful — so a second's worth is bundled and sent once.

The 30-second ECG recording isn't streamed live at all — it's too big, and there's no reason to
watch it in real time. It's sent once at the end, thinned out, since a graph a few hundred
pixels wide can't show 15,000 points anyway.

Finally, if the internet drops mid-session, the phone stores everything locally and uploads it
when the connection returns — nothing is lost.

---

## 11. State machines

### Technical

Both apps run the same phase model, kept in step by `/cmd` and `/state`.

```
IDLE ──CALIBRATE──▶ CALIBRATING ──(30 s, ≥1000 samples)──▶ READY
                          │                                  │
                          └────(insufficient)───▶ ERROR       │ START
                                                              ▼
                                     STOPPED ◀──STOP──── ACTIVE ⇄ PAUSED
                                                          PAUSE/RESUME
```

`READY` separates a captured baseline from a running session. It originated as a hardware
constraint — ECG cannot overlap the continuous trackers, so calibration had to terminate fully
before a session could begin — and is retained now for a different reason: it is the state in
which the therapist reviews the baseline and decides whether to proceed. `startSession()`
refuses unless a `CalibrationProfile` exists, so the gate is structural rather than advisory.

Watch-side `Calibrating` carries `secondsRemaining` and `hasContact`. The latter was driven by
the ECG `LEAD_OFF` flag; with PPG there is no contact flag, so the watch reports capture
progress only.

Ordering is enforced at every transition: `stopAll()` precedes `startPpg()`, verified by a test
asserting call order rather than final state. That guarantee still matters — it is what would
allow ECG to be reintroduced safely on provisioned hardware.

### In plain terms

Both apps track the session through the same set of stages, and the phone keeps the watch in
step by sending commands.

There's a distinct "ready" stage between calibrating and running. It's where the therapist looks
at the baseline and decides whether to go ahead — and the app simply refuses to start a session
without one, so it can't be skipped by accident.

While calibrating, the watch shows a countdown of how much longer the patient needs to sit
still.

---

## 12. Testing strategy

### Technical

**91 tests, 0 failures** — 23 wear, 68 mobile. All run on the JVM in seconds, no device
required.

| Suite | Covers |
|---|---|
| `WireFormatTest` (wear) | Exact JSON field names; that `rrIntervalsMs` is *absent*; defaults encoded |
| `SessionStateMachineTest` (wear) | Full state machine on virtual time; tracker ordering; service lifecycle |
| `SyntheticSignalsTest` (wear) | Generated waveforms contain recoverable beats |
| `HrvMetricsTest` (mobile) | HRV maths against hand-computed values |
| `BeatDetectionTest` (mobile) | Detectors recover known RR intervals under noise, drift, notch, bad-status; sub-sample interpolation |
| `CalibrationBaselineTest` (mobile) | Baseline derivation and the quality gate, using real recordings as reference cases |
| `AlertEvaluatorTest` (mobile) | Thresholds, hysteresis, quality gating, zero-baseline guard |
| `SessionSummaryTest` (mobile) | Statistics, coverage, time-in-level, peak retention |

**Real failures are kept as regression tests.** The rejected 480 ms baseline and the accepted
78 ms one are both encoded in `CalibrationBaselineTest` with their actual beat counts and
durations, so the quality gate is tested against measurements rather than invented numbers. The
interpolation test uses a true RMSSD of 20 ms — deliberately *half* the 25 Hz sampling interval,
which is impossible to recover without sub-sample peak localisation.

**Ground-truth methodology.** `SyntheticSignals` generates ECG and PPG from an *explicit list of
RR intervals*, so the correct answer is known before any detector runs. Tests assert the
detectors recover the intervals that were put in — not merely that they find "some" peaks.

Calibration uses **virtual time**, so the 30-second capture completes instantly.

**On-device testing without hardware.** Two independent mechanisms:

- Watch: `-PfakeSensors=true` substitutes synthetic sensors;
  `-PloopbackChannel=true` additionally removes the phone dependency. A debug-only
  `DebugCommandReceiver` (debug source set — absent from release builds) drives the state
  machine via `adb`.
- Phone: `-PsimulatedWatch=true` substitutes a `SimulatedWatch` that streams synthetic ECG and
  PPG through the **real** channel and message flows, so listener parsing, detection, baseline
  derivation and alert evaluation all execute genuinely. It includes a deliberate stress ramp
  (45–90 s) driving heart rate to ~97 bpm and collapsing variability, because a steady synthetic
  patient would never cross its own thresholds and the alerting path would go untested.

The phone simulator exists because **emulator-to-emulator Data Layer pairing is impossible**:
Play Services exposes `Wearable.API` only via the companion app, and the current companion app
supports Bluetooth pairing only. Confirmed by `API_UNAVAILABLE` at runtime.

### In plain terms

There are 85 automated tests that run in a couple of seconds without any watch or phone
attached.

The key idea: the tests **build fake heartbeat recordings from a known list of gaps between
beats**, then check the software recovers exactly those gaps. That's much stronger than checking
it "finds some heartbeats" — it proves the numbers are right, not just present.

Tests also deliberately break things: adding electrical noise, simulating a wrist moving, adding
the secondary pulse bump, marking samples as sensor-rejected, feeding in completely flat
recordings. Each has a specific failure it's guarding against.

For testing on emulators, both apps can run on fake data. The phone version includes a
deliberate "stress ramp" — the simulated patient gets progressively more stressed between 45 and
90 seconds — because a perfectly calm simulated patient would never trigger an alert, so the
alert system would never actually be exercised.

That phone simulator exists out of necessity: it turns out **two emulators simply cannot talk to
each other** using Google's wearable system. The required companion app only pairs over real
Bluetooth. So the phone side is tested by feeding synthetic data through the genuine receiving
code instead.

---

## 13. Validation status and known limitations

### Technical

#### Verified on hardware

Galaxy Watch 4 Classic (SM-R920) paired with a Galaxy A04e (SM-A042F, Android 14):

- Command delivery over the Wearable Data Layer, both directions
- Channel streaming (`/ppg`) and messaging (`/hr`, `/state`, `/sensor_error`)
- PPG acquisition via `PPG_GREEN` — ~2,700 samples over ~106 s at 25 Hz, quality 100%
- Baseline derivation with the quality gate accepting a sound recording (116 beats, RMSSD 78 ms,
  HR 64) and rejecting a poor one (64 beats, RMSSD 480 ms)
- Full session: `START → PAUSE → RESUME → STOP`, 144 readings over 160 s
- Alerting against a real baseline: a genuine elevation to 89 bpm against a 64 bpm baseline
  (+39%, past the +30% HIGH threshold) escalated correctly
- Background operation — sensors continue with the watch screen off, via the health foreground
  service
- Firebase authentication and offline persistence on the phone

#### Resolved assumptions

- **`LEAD_OFF`** reports `-1` on this device, not the `0`/`1` originally assumed. Moot, since
  ECG is unavailable.
- **`ECG_ON_DEMAND`** is reported as supported by `getTrackingCapability()` and does stream, but
  the electrode never energises (§3).
- **Foreground activity launch** works; it is now required for *every* sensor command, because
  only a visible component may start the foreground service.

#### Outstanding

- **Absolute HRV values are not clinically comparable.** PPG at 25 Hz over-reports RMSSD by
  roughly 1.7× against the watch's own inter-beat intervals. Valid for within-session change,
  not for comparison with published ECG-derived figures (§3).
- **Detection is tuned on a stationary wrist.** A patient moving in VR will produce far more
  artefact than anything tested. The quality gate should reject the worst of it, but the
  thresholds will need revisiting against real exposure-session recordings.
- **Heart rate batching persists** at roughly 12-second intervals despite `flush()`.
- **ECG requires Samsung Health Monitor provisioning**, and public distribution requires
  Samsung app verification (package name plus SHA-256).
- `SyntheticSignals` is duplicated between the wear and mobile modules. A shared `:core` module
  would be the correct remedy and would also house the Firebase DTOs.
- **No desktop application or Unity integration yet.** Persistence and live-streaming design is
  in `DATA_MODEL.md`; only phone-side authentication is implemented.
- **Security is designed but not built** — see `DATA_MODEL.md` §6 and §10. No rules are deployed
  yet, and a retention policy, Data Processing Agreement and DPIA are required before any real
  patient data is handled.

### In plain terms

**The system now works end to end on real hardware.** A real watch on a real wrist produces a
real baseline, a real session runs against it, and when the wearer's heart rate genuinely rose
to 89 against a resting 64, the system raised the alert it should have. The sensors also keep
working with the watch screen off, which was the last practical blocker.

Several things I assumed at the start turned out to be wrong, and are now settled by
measurement rather than inference — the contact flag reports a value nobody documented, the ECG
hardware never switches on, and the app must be visible on screen for a moment before it can
start monitoring in the background.

What remains genuinely open:

The **numbers are relative, not clinical**. They reliably show whether a patient is more or less
stressed than at their own rest, but shouldn't be quoted against published research figures.

**Everything so far was measured sitting still.** A patient moving around in a VR headset will
produce much messier signals, and the settings will likely need adjusting against real session
recordings.

And to be explicit: **the security design exists on paper but none of it is built.** No access
rules are live. That must be finished before this touches real patient data.

---

## Appendix A — Key constants

| Constant | Value | Location |
|---|---|---|
| PPG sampling rate | 25 Hz | `SyntheticSignals.PPG_HZ` |
| **Baseline capture duration** | **120 s** | `SessionRepositoryImpl.CALIBRATION_SECONDS` (mobile) |
| Minimum RR intervals for a baseline | 15 | `CalibrationRepositoryImpl.MIN_INTERVALS` |
| Minimum detection consistency | 0.80 | `HrvMetrics.MIN_DETECTION_CONSISTENCY` |
| Plausible resting HR | 35–120 bpm | `HrvMetrics` |
| Maximum resting RMSSD / SDNN | 200 ms | `HrvMetrics` |
| Analysis window | 30 s | `PpgWindow.DEFAULT_WINDOW_MS` |
| Analysis interval | 1 s | `SessionRepositoryImpl` (mobile) |
| PPG band-pass | 0.5–4 Hz | `PpgBeatDetector` |
| PPG refractory | 300 ms | `PpgBeatDetector` |
| PPG threshold percentile | 90th | `PpgBeatDetector` |
| Minimum signal quality | 60% | `PpgBeatDetector.MIN_QUALITY` |
| Minimum intervals for HRV | 5 | `PpgBeatDetector.MIN_INTERVALS_FOR_HRV` |
| Plausible RR range | 300–2000 ms | `BeatPlausibility` |
| Sensor flush interval | 2 s | `SessionRepositoryImpl.FLUSH_INTERVAL_MS` (wear) |
| Alert hysteresis margin | 10% | `AlertEvaluator` |
| Alert repeat interval | 30 s | `AlertEvaluator` |

Retained but unused in the current configuration, since ECG is unavailable (§3):

| Constant | Value | Location |
|---|---|---|
| ECG sampling rate | 500 Hz | `EcgPacket.ECG_SAMPLING_HZ` |
| ECG band-pass | 5–15 Hz | `PanTompkins` |
| ECG integration window | 150 ms | `PanTompkins` |
| ECG refractory | 200 ms | `PanTompkins` |

## Appendix B — Wire formats

```jsonc
// /ecg  (channel, newline-delimited, calibration only)
{ "timestampMs": 0, "endTimestampMs": 0, "ecgMv": [0.01],
  "sequence": [0], "leadOff": 0 }

// /ppg  (channel, newline-delimited, session only)
{ "timestampMs": 0, "endTimestampMs": 0, "green": [0], "ir": [0],
  "red": [0], "greenStatus": [0] }

// /hr   (message)
{ "timestampMs": 0, "hr": 72, "hrStatus": 1, "ibiList": [830, 815] }

// /calibration  (message, sent once on completion)
{ "startedAtMs": 0, "endedAtMs": 0, "sampleCount": 15000,
  "samplingHz": 500, "contactLossCount": 0, "complete": true }

// /state         { "state": "ACTIVE" }
// /sensor_error  { "code": "PERMISSION_DENIED", "message": "..." }
// /cmd           CALIBRATE | START | PAUSE | RESUME | STOP   (plain UTF-8)
```

## Appendix C — Module layout

```
wear/                          Galaxy Watch — capture and transport only
  data/sensor/                 SamsungSensorDataSource, FakeSensorDataSource,
                               SyntheticSignals, packet models
  data/channel/                WearChannelDataSource, LoopbackChannelDataSource
  domain/                      SessionState, CalibrationSummary, SessionRepository
  service/                     WearCommandListenerService, SensorForegroundService
  presentation/                Watch UI
  src/debug/                   DebugCommandReceiver (never in release)

mobile/                        Phone — all analysis
  data/channel/                MobileChannelDataSource (/ppg, /ecg)
  data/message/                MessageDataSource (/hr, /calibration, /state, /sensor_error)
  data/dto/                    WatchPackets — phone-side wire models
  data/simulation/             SyntheticSignals, SimulatedWatch
  domain/analysis/             PanTompkins, PpgBeatDetector, SignalFilters, HrvMetrics,
                               PpgWindow, AlertThresholds, AlertEvaluator,
                               SessionSummaryBuilder
  domain/model/                CalibrationProfile, BiometricSample, Alert, SessionSummary,
                               SessionPhase
  domain/repository/           CalibrationRepository, SessionRepository
  service/                     WatchMessageListenerService, WatchChannelListenerService
  presentation/session/        Therapist UI, waveform rendering
```

## Appendix D — Build flags

| Flag | Effect |
|---|---|
| `-PfakeSensors=true` | Watch uses synthetic sensors instead of Samsung Health |
| `-PloopbackChannel=true` | Watch logs transmissions instead of sending to a phone |
| `-PsimulatedWatch=true` | Phone substitutes a synthetic watch, with a stress ramp |

```bash
# Watch, standalone on one emulator
./gradlew :wear:installDebug -PfakeSensors=true -PloopbackChannel=true

# Phone, standalone on one emulator
./gradlew :mobile:installDebug -PsimulatedWatch=true

# All tests
./gradlew test
```

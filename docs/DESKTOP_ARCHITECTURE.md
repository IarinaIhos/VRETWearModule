# VRET — Desktop Therapist Console

Companion to [ARCHITECTURE.md](ARCHITECTURE.md) (signal acquisition and processing) and
[DATA_MODEL.md](DATA_MODEL.md) (persistence and real-time channels). This document covers the
**Electron console the therapist actually operates**: its architecture, why that architecture,
and what has been built.

Status: **phases D0–D6 implemented and verified on hardware** (2026-08-06). A therapist can sign
in, select a patient, start a session, calibrate, run, pause, resume and stop it — driving a
phone and a watch neither of which anyone touches. Session reports with per-signal graphs (D7)
and VR (D8+) remain design.

---

## 1. Architectural model

**Clean Architecture with Ports and Adapters at the boundaries, MVVM in the presentation layer.**

```
domain/          entities and rules. Imports nothing.
application/     use cases and PORTS — the interfaces this app needs, declared by it
infrastructure/  ADAPTERS implementing those ports (Firebase today, WebRTC later)
presentation/    React components and Zustand view models. Talks only to application/.
```

The dependency rule — `domain` imports nothing, `application` imports only `domain`,
`presentation` never imports `infrastructure` — is **enforced by `eslint-plugin-import`'s
`no-restricted-paths`**, not merely documented. Clean Architecture holds only until someone
imports a Firebase type into a component "just for now"; making that a build failure is the
difference between an architecture and an aspiration.

### 1.1 Why this model, in evidence rather than principle

The phone's domain layer knew nothing about storage. When the entire Firebase layer was added to
it — Firestore records, RTDB live channel, command consumption, presence — **not one line of the
analysis pipeline changed**. That is the argument for repeating the discipline here, and it is a
measured result rather than a stylistic preference.

The ports also earn their keep concretely. Deployment is currently same-network, with VR video
planned as a direct peer connection; when that has to traverse the internet, a relayed transport
is a new adapter behind the existing `VideoTransport` port rather than a redesign.

### 1.2 Composition

`src/renderer/src/composition.ts` is the only module that knows both an interface and its
implementation. Everything else depends on the interface, so substituting an emulator-backed
gateway for tests is a change in one file.

---

## 2. Electron process model

| Process | Owns | Does not own |
|---|---|---|
| main | window lifecycle, credential storage, updates | any clinical logic |
| preload | a single `contextBridge` surface | anything general-purpose |
| renderer | Firebase, WebRTC, all UI and state | privileged APIs |

Firebase and WebRTC live in the **renderer** because both are browser APIs. Moving them to the
main process would mean reimplementing real-time listeners and `RTCPeerConnection` over IPC for
no benefit, while widening the privileged surface.

Security posture, stated explicitly because Electron's defaults have a reputation and this
application handles Article 9 health data:

- `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`
- a Content-Security-Policy permitting only Firebase's endpoints; no remote scripts, ever
- external links forced out to the system browser — nothing outside the app renders in its window
- the preload bridge exposes exactly one field; each addition is a deliberate hole, not an
  escape hatch

---

## 3. Three transports, one rule

| Carries | Transport | Because |
|---|---|---|
| the clinical record | Firestore | durable, queryable, survives everything |
| live metrics, waveform, commands, presence | Realtime Database | small, fast, overwritten, ephemeral |
| VR video *(planned)* | **WebRTC, peer to peer** | never touches Firebase |

For video, **Firebase is the rendezvous, not the pipe**: the SDP offer/answer and ICE candidates
travel through RTDB while the media flows directly between headset and console. Routing video
through Firebase would be possible and wrong — bandwidth cost scaling with session length,
added latency, and the patient's visual field stored on infrastructure that would then need
defending under Article 9.

---

## 4. What the console reads and writes

**Reads:** patients, sessions, sample chunks, alerts, the live channel, presence, command status.

**Writes:** exactly two things — session documents (creation, and `activeSessionId`), and
commands.

It never writes biometric data. The phone is the only component holding the complete data set,
so a console-authored record would have silent gaps whenever it was closed or disconnected.

### 4.1 Security rules are not filters

Firestore evaluates a rule against a query *without running it* and refuses any query it cannot
prove will return only readable documents. Listing a patient's sessions by `patientId` alone is
rejected outright with `permission-denied` — not filtered down — because nothing in that query
guarantees the results belong to the caller.

Constraining on `therapistId` as well makes the query provably safe. This is the reason
`therapistId` is denormalised onto sessions, and it turns what would look like sloppy schema
design into a consequence of the ownership model.

### 4.2 Live data has no history

`live/{sessionId}` is overwritten once per second, so it carries no past. A console opened
mid-session sees the current value instantly and an empty graph.

The console therefore accumulates ticks as they arrive and says so in the interface: the trend
chart states that it fills forward from the moment of connection and points at the session report
for the complete recording. Backfilling from Firestore was considered and rejected for now —
stitching a historical query onto a live stream means defending the join, and the report already
serves history properly.

---

## 5. Session control

### 5.1 Legal transitions live in the domain

`domain/controls.ts` maps session phase to available commands. The watch enforces the same state
machine; mirroring it means a therapist is never offered an action that will be refused — the
difference between a disabled control and an unexplained failure.

| Phase | Available |
|---|---|
| created / unknown | calibrate |
| calibrating | stop only — a capture must not be interrupted, but a clinician must always be able to end things |
| ready | calibrate, start — recalibration stays available because a restless capture is worth redoing before it becomes the baseline |
| active | pause, stop |
| paused | resume, stop |
| stopped / aborted | calibrate only |

That last row is deliberate. The relay's pipeline survives a stop and could start again
immediately, but **a baseline belongs to one session**: it is written to the session document
when calibration completes, so a session started on the previous recording's baseline would have
none of its own and every threshold in it would be measured against numbers stored elsewhere.
Offering only calibration makes the correct path the available one.

### 5.2 Gating, and what does not gate

Controls are disabled, with the reason shown, when the phone is offline or cannot reach the
watch — conditions that genuinely make a command undeliverable.

`sensorError` deliberately does **not** disable them. It describes what went wrong last time, not
whether the relay can act now; "could not find a stable pulse" is a reason to try again, and
gating on it would lock the therapist out of the very command that clears it. An advisory message
must never be able to deadlock the controls.

### 5.3 `completed` means accepted, not finished

A calibration command reports `completed` within milliseconds while the capture runs for another
minute. The command protocol answers *"is the device listening and able"*; progress comes from
the session phase on the live channel. A progress indicator wired to command status would vanish
instantly while the work continued.

The console also distinguishes **"nobody answered"** from **"it failed"**: a command still
`pending` past its timeout reports that the phone never claimed it, while a `failed` one shows
the reason the phone gave. Different problems, different fixes.

---

## 6. Implemented phases

| Phase | Scope | State |
|---|---|---|
| D0 | Electron shell, security posture, enforced layering | done |
| D1 | Therapist authentication | done |
| D2 | Domain entities and ports | done |
| D3 | Firestore read adapters | done |
| D4 | Patient list, session history, session detail | done |
| D5 | Live view — metrics, PPG waveform, trends, alerts | done |
| D6 | Session commands, presence gating, calibration countdown | done |
| D7 | Session report with a graph per signal | design |
| D8 | VR telemetry, then WebRTC video | design |

Charts use **uPlot** on canvas. An SVG charting library creates a DOM node per point; a waveform
of 250 points redrawing every second, and reports running to thousands of points per signal, is
where that becomes visible.

---

## 7. Three bugs worth recording

All three were invisible to the compiler and to reasoning, and appeared only on real devices with
real timing. They are the argument for the emulator test suites still outstanding in phases 2
and 5 of [DATA_MODEL.md](DATA_MODEL.md).

**A silently blocked activity launch.** The watch obeyed commands when its screen was awake and
ignored them when asleep. `startActivity` from a background service does not throw when Android
blocks it, so the fallback behind a `runCatching` success check was unreachable. Written up in
[ARCHITECTURE.md](ARCHITECTURE.md) §6.

**An index that lied in both directions.** `sessionIndex.active` was set at bind and at stop, and
therefore wrong for a re-calibrated session and for one the phone had moved away from. See
[DATA_MODEL.md](DATA_MODEL.md) §4.2a.

**A stale binding.** The console read `activeSessionId` once at sign-in. After it started a
session, its own copy was out of date, so it subscribed to one session while the phone recorded
another — rendering an empty live view that was working perfectly, on the wrong session. The
binding is now followed, never snapshotted.

The common thread is worth stating: none of these produced an error. Each produced *plausible
wrong behaviour* — a quiet watch, a flag with a believable value, an empty graph. In a system
whose entire purpose is to tell a clinician what is happening, that class of failure is the one
to design against.

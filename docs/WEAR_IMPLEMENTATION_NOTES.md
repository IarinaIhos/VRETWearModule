# Watch application — implementation notes and code walkthrough

Material harvested from the code comments before the cleanup pass, expanded into plain
language. Part 1 and 2 feed thesis Sections 5.5 (acquisition and transport) and 5.8
(communication with the watch). Part 3 records the abandoned ECG path for Section 5.12.
Part 4 is a guided reading order through the module.

---

## Part 1 — Architecture, precisely

The wear module is one Android application with four layers. Dependencies point downward
only: presentation → domain → data, with `service/` on the side implementing an interface
the domain declares.

### `presentation/`
- **`MainActivity`** — the single activity. Three jobs: (1) request the health permissions
  at launch; (2) observe `sessionState` and start/stop the foreground service whenever
  `needsSensors` changes — the activity does this, not the command listener, because
  Android forbids a background component from starting a foreground service; (3) publish
  `isVisible` (a `@Volatile` companion flag) so the command listener can tell whether the
  UI is in front. There is no way to ask Android whether a background activity launch
  succeeded — it is blocked silently, not with an exception — so the activity reporting
  its own visibility is the only reliable signal.
- **`SessionViewModel`** — nearly empty on purpose. It re-exposes the repository's
  `StateFlow<SessionState>` (the state survives the activity dying because the repository
  owns it, not the ViewModel) and holds one extra flow: `sensorsGranted`, fed by the
  permission launcher result.
- **`SessionScreen`** — pure Compose function of the state. Maps each `SessionState` to a
  headline, a detail line, and a status dot colour; the background palette inverts while
  monitoring so an active session is recognisable at a glance. No button exists anywhere:
  the patient can see, never act (thesis FR-15/NFR-2).

### `domain/`
- **`SessionRepository`** (interface) — the five session operations
  (start/pause/resume/stop + the state flow). The UI and the command listener both talk
  to this interface only.
- **`SessionRepositoryImpl`** — the heart of the watch. A *stateful* repository: it owns
  the session state machine (`MutableStateFlow<SessionState>`), a `transitionLock` mutex
  so two commands cannot interleave a transition, the discovered `phoneNodeId`, and the
  list of `streamJobs` (the coroutines pumping sensor flows into the channel). This is
  the deliberate deviation from textbook MVVM: the repository is not a cache in front of
  a database — it is a domain service that *drives* the device.
- **`SessionState`** — a sealed class: `Idle`, `Active`, `Paused`, `Stopped`,
  `Error(message)`. (A `Ready` state and a `Calibrating` state existed while the watch
  still ran its own ECG calibration; both left with that path.) Two derived properties: `needsSensors` (does this state require the
  foreground service) and `wireName` (the stable string sent to the phone — the desktop
  gates its buttons on these names, so they are a wire contract, not display text).
- **`ForegroundServiceController`** (interface) — two methods, `start()`/`stop()`. Exists
  so the repository can control the service without holding an Android `Context`; the
  implementation lives in `service/`. This is dependency inversion at its smallest.

### `data/sensor/`
- **`SensorDataSource`** (interface) + packet models. The packets are the wire contract
  with the phone:
  - `PpgPacket` — `timestampMs`/`endTimestampMs` (the batch envelope) plus parallel
    per-sample lists `green`, `ir`, `red`, `greenStatus`. The status list matters because
    green drives HRV and bad samples must be maskable downstream on the phone.
  - `AccelPacket` — deliberately the *same envelope shape* as `PpgPacket` (`timestampMs`,
    `endTimestampMs`, parallel lists `x`, `y`, `z`). The phone spreads samples evenly
    across the reported interval; with one shared shape, one spreading implementation
    timestamps both streams, and their alignment is what the whole motion-weighting
    scheme rests on. `sampleCount` returns the *shortest* axis length so a truncated
    batch can never index past the end of another axis.
  - `HrPacket` — the sensor's own 1 Hz heart rate plus the inter-beat intervals it marked
    valid. Used only as an independent cross-check on the phone; never feeds a metric.
  - `SensorError` (sealed) + `SensorException` — typed failures with a code and an
    operator-readable message, forwarded to the phone over `/sensor_error`.
- **`SamsungSensorDataSource`** — the facade over the Samsung Health Sensor SDK. See the
  pipeline walkthrough below for its traps.
- **`FakeSensorDataSource`** + **`SyntheticSignals`** — emulator stand-in. Replays
  deterministic synthetic waveforms generated from a known RR series in real time, so the
  full watch→phone pipeline runs on an emulator where the Samsung service does not exist.
  The synthetic accelerometer emits gravity-on-one-axis plus noise matched to the real
  device (4141 counts ± ~20), so emulator runs and device runs agree about how much a
  still wrist moves.

### `data/channel/`
- **`ChannelDataSource`** (interface) — everything the watch may say to the phone.
- **`WearChannelDataSource`** — the real implementation over the Wear OS Data Layer.
  High-rate streams (`/ppg`, `/accel`) go over `ChannelClient` sockets as
  newline-delimited JSON; low-rate traffic (`/hr`, `/state`, `/sensor_error`) goes as
  individual `MessageClient` messages. The private `ChannelWriter` class owns one
  channel's lifecycle: a mutex serialises writes (interleaved packets would corrupt the
  line-based stream), and `open()` is bounded by an 8-second timeout.
- **`LoopbackChannelDataSource`** — logs what would have been sent, for single-emulator
  runs with no paired phone.

### `service/`
- **`SensorForegroundService`** — a foreground service of type `health` with a
  low-importance notification. Its only purpose is existence: while it runs, the
  continuous trackers keep delivering after the screen sleeps. `START_STICKY`, and
  promotion to foreground happens in `onStartCommand` (not `onCreate`) so a restart also
  re-enters the foreground.
- **`WearCommandListenerService`** — a `WearableListenerService` bound to message path
  `/cmd` in the manifest. Receives the phone's plain-text commands and dispatches them.
- **`WearForegroundServiceController`** — the `ForegroundServiceController`
  implementation; its `start()` is best-effort because a background component may be
  refused (the activity is the reliable starter).

### `WearAppContainer` (composition root)
Manual service-locator DI: a process-wide `object` with double-checked-locking accessors.
Two design facts live here:
1. **One repository per process.** The activity and the command listener must share the
   instance. When each built its own, the UI observed a state machine that nothing was
   driving — the watch displayed "WAITING" forever while commands executed against a
   different object.
2. **`commandScope`** — a process-lifetime `CoroutineScope` on which commands run.
   `WearableListenerService` is destroyed moments after `onMessageReceived` returns; it
   is built for handlers that finish immediately. Starting a session is not immediate (it
   discovers the node, connects the health service, opens a channel — each an awaited
   round trip), so a coroutine on a service-owned scope was cancelled mid-work. The
   cancellation was invisible: `CancellationException` is rethrown rather than logged
   (correctly — a cancelled coroutine has not failed), so nothing appeared in any log
   while the phone recorded minutes of nothing. Commands therefore run on a scope owned
   by the process, which nothing cancels.

Also here: sensor and channel implementations are chosen *independently* by build flags
(`-PfakeSensors`, `-PloopbackChannel`), so a paired emulator can use synthetic sensors
with the real Data Layer — the phone side is then genuinely exercised.

### Patterns, named
MVVM (presentation), stateful Repository (domain), ports-and-adapters in miniature
(`SensorDataSource`/`ChannelDataSource`/`ForegroundServiceController` interfaces with
swappable implementations), Observer (Kotlin `SharedFlow`/`StateFlow`), Facade
(`SamsungSensorDataSource` over the SDK), a mutex-guarded finite state machine
(`SessionState` + `transitionLock`), Service Locator DI (`WearAppContainer`), and
build-time selected test doubles.

---

## Part 2 — The pipeline, step by step (thesis 5.5 / 5.8 material)

### Step 0: a command arrives
The phone sends a UTF-8 string (`START`, `PAUSE`, `RESUME`, `STOP`) on message path
`/cmd`. The manifest's intent filter (`pathPrefix="/cmd"`) is what routes it — an
undeclared path is simply never delivered, with no error on either side. The listener
launches the handler on `WearAppContainer.commandScope` (see above), and for commands
that start sensors it first brings the activity forward — via a full-screen-intent
notification when the direct launch is blocked (`MainActivity.isVisible` decides).

### Step 1: session start (`SessionRepositoryImpl.startSession`)
Under `transitionLock`:
1. `resolvePhoneNode()` — `CapabilityClient.getCapability("vret_phone_app", REACHABLE)`,
   first reachable node, cached in `phoneNodeId`. Fails with an operator-readable message
   if no phone is reachable.
2. `sensorDataSource.connect()` — `HealthTrackingService.connectService()` is
   asynchronous; the callback-based `ConnectionListener` is bridged to a
   `CompletableDeferred` awaited with a 10 s timeout (`CONNECT_TIMEOUT_MS`). Without the
   wait, every tracker request races the connection and intermittently returns nothing.
3. `serviceController.start()` — foreground service up (best-effort here; the activity's
   state observer is the reliable path).
4. `channelDataSource.openPpgChannel(nodeId)` — bounded open, see Step 3.
5. `launchStreams(nodeId)` — four collector coroutines (PPG, accel, HR, and a 2 s flush
   loop), recorded in `streamJobs`.
6. `startPpg()` + `startHr()` — trackers on; state becomes `Active` and is published.
7. **Motion last, and "quietly"** (`startMotionQuietly`): open `/accel`, start the
   accelerometer, and swallow every failure with a warning. Motion qualifies the PPG; it
   is not a clinical signal. A session without motion behaves exactly like the system
   before motion existed (every window fully trusted — the phone's
   `MotionWeights.TRUSTED` fallback). Ordering matters too: opening the motion channel
   before the trackers once meant a slow phone held up PPG itself — the session recorded
   nothing rather than recording without motion.

### Step 2: acquisition (`SamsungSensorDataSource`)
- Trackers used: `PPG_GREEN` (preferred; fallback `PPG_CONTINUOUS` with all three
  wavelengths), `HEART_RATE_CONTINUOUS`, `ACCELEROMETER`. Nominal 25 Hz for PPG and
  accel; the phone derives the *effective* rate from packet timestamps.
- **The dual key-set trap** (SDK finding worth thesis prose): the green channel is keyed
  `ValueKey.PpgGreenSet.PPG_GREEN` when the tracker was requested as `PPG_GREEN`, but
  `ValueKey.PpgSet.PPG_GREEN` when requested as `PPG_CONTINUOUS`. Reading an absent key
  does not throw — it returns the type default, i.e. a silent stream of zeros,
  indistinguishable from a dead sensor. The code therefore tries both key sets per
  sample, and `diagnosePpgKeys` logs once per session which set actually carries values.
- Batches arrive in `TrackerEventListener.onDataReceived`; values are extracted into the
  packet models and emitted on buffered `SharedFlow`s (`tryEmit`, capacity 256 for the
  high-rate streams) — the SDK callback thread is never blocked.
- Heart rate packets are emitted even when the status says poor contact, so a dropout
  shows as a gap on the therapist's chart rather than a stale value that looks real.
- **The gravity diagnostic** (`diagnoseAccel`): accelerometer counts are device-specific
  raw integers; the one constant that cannot be guessed is how many counts equal 1 g. On
  the first accelerometer use it accumulates ~5 s of samples and logs the magnitude
  distribution plus per-axis means. Measured on the SM-R920 over three orientations:
  mean 4141 counts, worst-case orientation error ±1.25 %. The nominal 4096 (±8 g,
  16-bit) is 2.3 % below the measured resting magnitude, which would make a perfectly
  still watch read 0.023 g of motion — above the still-wrist floor, so every still
  window would be marked active. Per-axis means let orientation be checked: rotate the
  wrist and the axes must redistribute while the magnitude stays put.
- **Flush loop**: the HR tracker withholds inter-beat intervals while the watch dozes
  and releases them in bursts of a minute or more. Nothing is lost, but a therapist
  reacting to a patient cannot wait a minute. `flush()` is called every 2 s
  (`FLUSH_INTERVAL_MS`) during a session to force steady delivery.

### Step 3: transport (`WearChannelDataSource`)
- Channels vs messages: `/ppg` and `/accel` are continuous 25 Hz streams — a socket-like
  `ChannelClient` channel each, carrying newline-delimited JSON (kotlinx.serialization).
  `/hr`, `/state`, `/sensor_error` are low-rate — individual messages.
- `Json { encodeDefaults = true }` is load-bearing: the status fields carry default
  values, and with defaults omitted the phone could not distinguish "valid" from
  "absent". A unit test (`WireFormatTest`) pins the field names because the watch and
  phone declare their models separately — nothing but that test keeps them in agreement.
- **The bounded open** (8 s, `OPEN_TIMEOUT_MS`): `openChannel` and `getOutputStream`
  await Wearable APIs with no timeout of their own. The caller holds the session's
  transition lock while opening, so an indefinite wait does not merely fail — it wedges
  the state machine, and every later START/STOP queues behind it with nothing logged.
  (Observed in practice: reinstalling the phone app mid-session left the watch
  permanently stuck.) The timeout converts that into a failed open the session survives.
- Writes are mutex-serialised per channel; an `IOException` on write closes the channel
  rather than corrupting the stream.

### Step 4: state and errors upward
Every state transition is mirrored to the phone as its `wireName` on `/state` (fire and
forget). Sensor errors stream to `/sensor_error` with a code and message; the repository
subscribes to `sensorDataSource.errors` once, in `init`.

### Step 5: stop/pause
`stopStreaming()`: cancel and join all `streamJobs`, `stopAll()` trackers (unset
listeners, null the references), close both channels, stop the foreground service.
`pauseSession` = stopStreaming + state `Paused`; `resumeSession` re-runs the start
sequence; `stopSession` additionally disconnects the health service and forgets the
phone node.

### Screen-off constraint (honest limitation, thesis 5.5/6)
`BODY_SENSORS_BACKGROUND` is requested in the manifest but denied on the test device, so
sensor delivery with the screen fully off is a stated limitation, mitigated by the
foreground service + `turnScreenOn` + the flush cycle. Verified behaviour: sessions
survive wrist-down; the explicit screen-off soak test is future work.

### Permissions (targetSdk 36 finding)
`BODY_SENSORS` alone covers every tracker only up to targetSdk 35. At 36 the SDK wants
one permission per sensor family: `android.permission.health.READ_HEART_RATE` (HR),
`android.permission.health.READ_OXYGEN_SATURATION` (PPG), plus Samsung's
`READ_ADDITIONAL_HEALTH_DATA` for raw sensor access. Declaring only `BODY_SENSORS`
yields `PERMISSION_ERROR` from every tracker. `ACTIVITY_RECOGNITION` must be *requested*
(not merely declared) or the health-type foreground service cannot start mid-session.
The health FGS type itself requires `FOREGROUND_SERVICE_HEALTH` plus at least one
qualifying sensor permission — `BODY_SENSORS` is not one of them on API 36.

---

## Part 3 — The abandoned ECG path (thesis 5.12 material)

Removed from the working tree in the cleanup of 2026-08-19; full implementation in git
history up to commit `8ae492f`.

What existed: a complete ECG calibration pipeline. The watch's `ECG_ON_DEMAND` tracker
captured a 30-second waveform at 500 Hz, streamed it live over a dedicated `/ecg`
channel (500 Hz × 30 s ≈ 15,000 samples — far past the ~100 KB message cap, hence a
channel), followed by a `CalibrationSummary` message telling the phone the sample count
and rate so its R-peak detector never assumed a frequency. The phone ran a Pan–Tompkins
detector (`PanTompkins.kt`, mobile) over the waveform to extract RR intervals for the
baseline. Contact was tracked via the lead-off flag (the electrode circuit closes when a
finger rests on the crown).

Why it was abandoned, in order of discovery:
1. **The electrode never closes its circuit** on the Galaxy Watch5 Pro without Samsung
   Health Monitor configured on a paired Samsung phone — third-party apps get a flat
   trace. This is a platform policy, not a code problem.
2. Even working, `ECG_ON_DEMAND` is **foreground-only and 30 seconds maximum**, requires
   the patient to hold a finger on the crown (an interaction burden the requirements
   forbid), and **cannot run concurrently** with the continuous PPG/HR trackers (the SDK
   returns invalid values), forcing a teardown/restart dance around every calibration.
3. The replacement: calibration reuses the session's own PPG stream — the phone sends
   the ordinary `START`/`STOP` to the watch and does the windowed baseline computation
   itself. The watch needed no calibration mode at all, which deleted a whole state
   (`Calibrating`) from its machine.

The thesis point: ECG would have been the better signal (it is the gold standard, and a
30 s capture at 500 Hz beats 120 s at 25 Hz), and the architecture supported it; the
consumer platform withheld it. The pivot demonstrates the layering worked — swapping the
calibration source touched the phone's calibration repository and deleted watch code,
but changed no analysis interfaces.

---

## Part 4 — Guided code reading order

Read in this order; each step says what to open, what to look at, and what it means.

**1. `WearAppContainer.kt`** — start here; it is the map. Look at: the two accessors and
`build()` (who gets constructed with what), `commandScope`, the build-flag selection.
Interpretation: this is the composition root — the only place that knows concrete
classes. Everything else sees interfaces.

**2. `domain/model/SessionState.kt`** — the vocabulary of the whole device. Look at: the
sealed subclasses, `needsSensors`, `wireName`. Interpretation: the watch is a state
machine; these are its states, and `wireName` is the contract the desktop's buttons gate
on.

**3. `domain/repository/SessionRepository.kt`** — the interface the UI and the command
listener share, plus `ForegroundServiceController` (why: the domain must not hold a
`Context`).

**4. `domain/repository/SessionRepositoryImpl.kt`** — the core. Read `startSession` top
to bottom against Step 1 of Part 2. Look at: `transitionLock` (one transition at a
time), `resolvePhoneNode` (capability discovery + caching), `launchStreams` (the four
collectors — three pumps and a flush loop), `startMotionQuietly` (motion may fail,
sessions may not), `stopStreaming` (symmetric teardown), `failWith` (every failure lands
in `SessionState.Error` with a readable message and a clean teardown), `setState` (state
mirrored to the phone). Interpretation: the repository owns the machine; the UI merely
watches it.

**5. `data/sensor/SensorDataSource.kt`** — the packets. Look at: the shared
envelope (`timestampMs`/`endTimestampMs` + parallel lists) on `PpgPacket` and
`AccelPacket`, `AccelPacket.sampleCount` (shortest axis), `HrPacket.isValid`, the
`SensorError` hierarchy. Interpretation: this file *is* the watch→phone data contract.

**6. `data/sensor/SamsungSensorDataSource.kt`** — the SDK facade. Look at: `connect()`
(async service bridged to a deferred with timeout), `startPpg()` (tracker selection and
the dual key-set comment), `emitPpg` (both key sets tried, status carried per sample),
`emitHr` (invalid readings still emitted), `diagnoseAccel` (the gravity measurement),
`flush()`/`stopAll()`. Interpretation: everything device-specific is quarantined here
behind `SensorDataSource`.

**7. `data/channel/ChannelDataSource.kt` + `WearChannelDataSource.kt`** — transport.
Look at: which paths are channels and which are messages and why; `ChannelWriter.open`
(the 8 s bound) and `write` (mutex + newline framing); `encodeDefaults = true`.
Interpretation: high-rate data flows over sockets, control traffic over messages; every
wait on the phone is bounded.

**8. `service/`** — all three files. Look at: the manifest intent filter for `/cmd`; the
`SENSOR_COMMANDS` set and `bringAppToForeground` in `WearCommandListenerService`
(full-screen intent because background launches fail silently); the health FGS type in
`SensorForegroundService`. Interpretation: how an unattended device receives orders and
stays alive.

**9. `presentation/`** — `MainActivity` (permission list — compare with the manifest;
the state-driven service start; `isVisible`), `SessionViewModel` (deliberately thin),
`SessionScreen` (state → text/colour mapping, no controls). Interpretation: the UI is an
optional observer; the session runs identically with the screen off.

**10. Test doubles and tests** — `FakeSensorDataSource`/`SyntheticSignals`/
`LoopbackChannelDataSource` (emulator rig; synthetic gravity matches the measured 4141),
then `wear/src/test/`: `SessionStateMachineTest` (virtual-time state machine tests),
`WireFormatTest` (pins the JSON field names), `SyntheticSignalsTest` (the generator's
claims are recoverable). Interpretation: the watch's behaviour is testable with no
watch.

**11. `wear/build.gradle.kts` + `AndroidManifest.xml`** — the build flags, the
permission block (per-family permissions at targetSdk 36), the `/cmd` path filter, the
`health` service type declaration.

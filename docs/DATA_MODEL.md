# VRET — Data Model, Real-Time Channels and Implementation Plan

Companion to [ARCHITECTURE.md](ARCHITECTURE.md), which covers signal acquisition and
processing. This document covers **persistence, ownership, real-time communication with the
desktop application, and the plan to build it**.

Status: **phases 1–4b implemented and verified end to end on hardware, and most of phase 7 with
them** (2026-08-06) — sign-in, session binding, calibration baseline, the live channel, sample
chunking, the summary, cleanup on stop, headless operation, and a desktop console that drives a
full session without anyone touching the phone or the watch. Outstanding: automated rules and
repository tests (5, and the tail of 2), the transfer function (6), the session report's
graphs (7), and Unity (8). Section 11 records the per-phase state; the console is documented
separately in [DESKTOP_ARCHITECTURE.md](DESKTOP_ARCHITECTURE.md).

---

## 1. Requirements this design satisfies

| Requirement | How it is met |
|---|---|
| Therapist sees the patient's state live | RTDB live channel, overwritten once per second (§4) |
| Every patient has a record holding all their sessions | Top-level `patients` collection, sessions reference it (§3) |
| Only therapists log in; patients have no credentials | Firebase Auth for therapists only; patients are records, not users (§2) |
| A patient belongs to a therapist | `patients/{id}.therapistId` — a reference, not containment (§3) |
| Patients can be transferred between therapists | Single ownership field + audited Cloud Function (§5) |
| Each patient is a separate instance | Patients are top-level documents, never nested under a therapist (§3) |

### The central modelling decision

The instinct to nest patients under the therapist who treats them is natural but wrong here,
and you identified why: **transfer**. If `therapists/{tid}/patients/{pid}/sessions/...` were the
shape, moving a patient would mean recursively copying every session and alert to a new path,
then deleting the originals — slow, non-atomic, and destructive if interrupted.

Instead, ownership is a **reference**:

```
patients/{patientId}
    therapistId: "abc123"      ← transfer changes this one field
```

The patient document and everything hanging off it never moves. This is why the requirement
"each client and all their information needs to be in a separate instance" is exactly right —
independence is what makes transfer safe.

---

## 2. Authentication and identity

**Firebase Auth, email/password, therapists only.**

Patients are **records, not user accounts**. They have no credentials and never sign in. Where
this document says "patient account" it means the patient's record and session history.

Both the **phone app and the desktop app sign in as the same therapist**. The phone is a
clinical instrument operated by the therapist, not a patient device — which is also why it is
safe for it to hold write access to the clinical record.

```
therapists/{therapistId}          ← document id IS the Firebase Auth uid
    displayName, email, organisation, createdAt, lastSeenAt
    activeSessionId : string      ← the session this therapist's phone is bound to
```

`activeSessionId` is how a phone is pointed at a session without anyone touching it: the phone
watches this one field and binds to whatever it names. Times are stored as Firestore
`Timestamp`, not epoch millis, consistently across every collection.

**Both clients must *follow* `activeSessionId`, never snapshot it.** Read once and cached, it
goes stale the moment anything moves the phone — including the console that did the moving —
and a stale binding means watching a different session from the one being recorded. That failure
is silent: the console renders an empty live view that is working perfectly, on the wrong
session.

`deviceId` exists because presence is keyed by device and the RTDB rules deliberately refuse a
read of the whole `presence` branch: a therapist should not be able to enumerate every device in
a deployment to find their own. The phone publishes this pointer at bind time, and the console
follows it to exactly one node.

Using the Auth uid as the document id means rules can compare `request.auth.uid` directly with
no lookup.

---

## 3. Firestore schema — the durable clinical record

```
therapists/{therapistId}
    displayName, email, organisation, createdAt, lastSeenAt
    activeSessionId      : string          ← the session this therapist's phone follows
    deviceId             : string          ← which presence node belongs to this therapist

patients/{patientId}                       ← TOP-LEVEL, independent instance
    therapistId          : string          ← current owner; the transfer field
    patientCode          : string          ← human-facing reference, e.g. "PT-0147"
    status               : active | archived
    clinical             : { phobiaType, diagnosisNotes, treatmentGoals }
    createdAt, updatedAt, createdBy

    identity/{profile}                     ← SUBCOLLECTION: directly identifying data
        firstName, lastName, dateOfBirth, email, phone, address

    consents/{consentId}                   ← GDPR lawful-basis record
        type, grantedAt, revokedAt, documentRef, capturedBy

    transfers/{transferId}                 ← append-only audit trail
        fromTherapistId, toTherapistId, at, reason, performedBy

sessions/{sessionId}                       ← TOP-LEVEL
    patientId            : string
    therapistId          : string          ← denormalised for querying and rules
    status               : created | calibrating | ready | active | paused | stopped | aborted
    createdAt, startedAt, endedAt
    baseline             : { rmssd, meanRr, pnn50, sdnn, hr, beatCount, samplingHz, capturedAt }
                           ↑ derived from resting PPG, not ECG — see the note in §3.4
    summary              : { … SessionSummary … }        ← written once on stop
    device               : { watchModel, phoneModel, appVersion }

    sampleChunks/{chunkId}                 ← history, batched (see §3.2)
        fromMs, toMs, samples: [ { t, hr, rmssd, sdnn, pnn50, meanRr,
                                   anxietyIndex, alertLevel, quality, beats } ]

    alerts/{alertId}
        t, metric, value, baseline, threshold, level, suggestedActions[]

    events/{eventId}                       ← phase changes and therapist actions
        t, type, actor, detail

    calibration/{profile}
        rrIntervals: [ … ], ecgDownsampled: [ … ], ecgStorageRef
```

### 3.1 Why identity is a subcollection

Directly identifying fields are separated from clinical and session data so that access,
encryption and **erasure** can target them independently. Under GDPR a patient may request
deletion of their personal data while the clinical record may need to be retained or
anonymised — with this shape, that is deleting one document rather than rewriting the record.

It also means a therapist's day-to-day views (patient list, session history) never load
identifying data unless it is actually needed.

### 3.2 Why samples are batched into chunks

At one reading per second, a 30-minute session produces 1,800 readings. Written as individual
documents that is 1,800 writes and, worse, **1,800 document reads every time the desktop opens
the history**.

Batching into 30-second chunks gives **60 documents** per session instead. Cost and load time
both drop by a factor of thirty, and the chunk is still small enough to render a chart from.

This costs nothing in responsiveness because **live display does not come from Firestore** — it
comes from the RTDB channel in §4. Firestore is the record; RTDB is the live view.

### 3.3 Required composite indexes

| Collection | Fields | Serves |
|---|---|---|
| `patients` | `therapistId ASC, updatedAt DESC` | "My patients, most recent first" |
| `patients` | `therapistId ASC, status ASC, patientCode ASC` | Filtered patient list |
| `sessions` | `patientId ASC, startedAt DESC` | "This patient's session history" |
| `sessions` | `therapistId ASC, startedAt DESC` | "My recent sessions across patients" |
| `sessions` | `patientId ASC, therapistId ASC, startedAt DESC` | The same history, read by a client |

That last index exists because **security rules are not filters**. Firestore evaluates a rule
against a query without running it, and refuses any query it cannot prove will return only
readable documents. A query filtering on `patientId` alone is rejected outright with
`permission-denied` — not filtered down — because nothing in it guarantees the results belong
to the caller. Constraining on `therapistId` as well makes the query provably safe, and is the
reason that field is denormalised onto sessions at all.

All five are created. Note that field names here are load-bearing in a way that fails quietly:
Firestore treats a misspelled field as absent rather than erroring, so a mismatch surfaces as a
permission denial or an empty result set, never as a schema complaint.

`startedAt` is stamped **once**, on the first transition into ACTIVE. Re-stamping it when a
paused session resumes would reorder that session in every history query above.

### 3.4 The baseline comes from PPG, not ECG

The design called for a 30 second ECG capture. In this deployment that is unavailable: the
Galaxy Watch ECG electrode never closes its circuit without the Samsung Health Monitor setup,
so the baseline is derived from a longer **resting PPG** capture instead.

Nothing downstream changes. Every consumer works from RR intervals and is indifferent to which
sensor produced them — which is precisely why `baseline.samplingHz` is recorded, as it is the
only place the difference remains visible. The trade is a noisier, lower-rate source, so the
capture runs longer and a restless one must be redone rather than accepted.

---

## 4. Realtime Database — the live channel

RTDB carries **only what must be seen instantly**. It is ephemeral: everything durable lives in
Firestore, and live nodes are removed once a session ends.

```
live/{sessionId}
    status        : "active"                                  ← on change
    watchState    : "ACTIVE"                                  ← on change
    calibrationSecondsRemaining : 45                          ← countdown, during capture only
    sample        : { t, hr, rmssd, sdnn, pnn50, meanRr,      ← OVERWRITTEN 1/s
                      anxietyIndex, alertLevel, quality, beats }
    waveform      : { t, hz, green: [ … ] }                   ← OVERWRITTEN 1/s
    lastAlert     : { t, metric, value, baseline, level, actions[] }
    updatedAt     : serverTimestamp

commands/{sessionId}/{pushId}                                 ← desktop → phone | VR
    target    : PHONE | VR                                    ← which consumer owns it
    type      : PAUSE | RESUME | STOP | DECREASE_INTENSITY | INCREASE_INTENSITY
    issuedAt, issuedBy, consumedAt

sessionIndex/{sessionId}                                      ← for RTDB rules only
    therapistId, patientId, active
```

### 4.1 The critical design decision: overwrite, don't append

If waveform samples were **appended**, the node would grow for the whole session. A therapist
opening the desktop 15 minutes in would download roughly 22,000 accumulated samples before
seeing anything.

Because `live/{sessionId}/sample` and `waveform` are **fixed-size and overwritten**:

- bandwidth is constant regardless of session length
- a late-joining desktop syncs instantly and immediately sees current state
- there is no cleanup burden during the session

History is a separate concern, served from Firestore chunks.

### 4.2 Write rates

| Stream | Native rate | Written as | Rationale |
|---|---|---|---|
| Computed metrics | 1/s | overwrite `live/…/sample` | Trivial volume |
| PPG waveform | 25 Hz (~5 batches/s) | **batched, 1 write/s**, last ~10 s | 5 writes/s is needlessly chatty |
| Alerts | sporadic | overwrite `lastAlert` **and** append to Firestore | Live cue plus durable record |
| Phase changes | sporadic | overwrite `status` | Trivial |
| Calibration capture | high rate | **never live** — Firestore/Storage at end | Thousands of samples is bulk, not a stream |

Expected latency is 50–200 ms: appropriate for a human-in-the-loop display, and explicitly
**not** suitable for closed-loop control. The therapist is the control loop.

`calibrationSecondsRemaining` is published because a therapist who never touches the phone
otherwise cannot tell a capture in progress from one that has silently wedged. It is the only
progress signal during the longest wait in the whole flow.

### 4.2a `sessionIndex.active` has to be maintained, not just set

The obvious implementation writes `active: true` when the phone binds and `false` when the
session stops. Two paths slip through it, and both were live bugs:

- a session that is **stopped and then calibrated again** becomes live a second time, while its
  index still says otherwise — publishing live data under a flag claiming nothing is running
- a session the phone **binds away from** stops being live without ever being stopped, leaving
  its flag `true` indefinitely with nothing behind it

So the flag is re-asserted on every non-terminal phase change, and leaving a session releases it
explicitly: its live node is removed and its index cleared. Nothing was insecure — the rules
authorise on `therapistId`, not on `active` — but this is the field a console would use to
answer "is this session running?", and it was answering wrongly in both directions.

### 4.3 `sessionIndex` exists because RTDB rules cannot read Firestore

RTDB security rules can only reference other RTDB paths. Since ownership lives in Firestore,
a small mirror is written when a session starts, so RTDB rules can authorise reads and writes
without a cross-database lookup.

---

## 5. Ownership and patient transfer

### 5.1 Why a Cloud Function rather than a client write

A transfer touches the patient document, potentially hundreds of session documents, and an
audit record. Performed from a client, a partial failure could leave sessions owned by neither
therapist — invisible to both. The clients also must not be trusted to rewrite ownership.

Transfer is therefore a **callable Cloud Function** running with admin privileges:

```
transferPatient({ patientId, toTherapistId, reason })

 1. assert caller is authenticated
 2. assert patients/{patientId}.therapistId == caller.uid       ← only the owner may transfer
 3. assert target therapist exists
 4. batched write (chunked at 500 operations):
       patients/{patientId}.therapistId  = toTherapistId
       sessions where patientId == …     .therapistId = toTherapistId
 5. append patients/{patientId}/transfers/{new}  (from, to, at, reason, performedBy)
 6. update RTDB sessionIndex entries for any active session
```

Idempotent and retryable: re-running a completed transfer is a no-op because step 2 fails once
ownership has already moved.

Security rules forbid clients from changing `therapistId` at all, so this function is the only
path.

### 5.2 Why history transfers with the patient

Sessions carry a denormalised `therapistId` so rules stay simple and queries work without
joins. On transfer, those are rewritten so the receiving therapist can see the patient's
history — which is normally the clinical intent. If retaining history with the original
therapist is ever required instead, that becomes a policy flag on the function rather than a
schema change.

---

## 6. Security rules

### 6.1 Firestore

```javascript
rules_version = '2';
service cloud.firestore {
  match /databases/{db}/documents {

    function signedIn()  { return request.auth != null; }
    function owns(pid)   {
      return get(/databases/$(db)/documents/patients/$(pid)).data.therapistId == request.auth.uid;
    }

    match /therapists/{therapistId} {
      allow read, update: if signedIn() && request.auth.uid == therapistId;
      allow create:       if signedIn() && request.auth.uid == therapistId;
    }

    match /patients/{patientId} {
      allow read:   if signedIn() && resource.data.therapistId == request.auth.uid;
      allow create: if signedIn() && request.resource.data.therapistId == request.auth.uid;

      // Ownership is immutable from a client: transfers go through the Cloud Function only.
      allow update: if signedIn()
                    && resource.data.therapistId == request.auth.uid
                    && request.resource.data.therapistId == resource.data.therapistId;

      allow delete: if false;                       // archive instead; erasure is deliberate

      match /identity/{doc}  { allow read, write: if signedIn() && owns(patientId); }
      match /consents/{doc}  { allow read, write: if signedIn() && owns(patientId); }
      match /transfers/{doc} { allow read: if signedIn() && owns(patientId);
                               allow write: if false; }   // function only
    }

    match /sessions/{sessionId} {
      allow read:   if signedIn() && resource.data.therapistId == request.auth.uid;
      allow create: if signedIn() && request.resource.data.therapistId == request.auth.uid;
      allow update: if signedIn()
                    && resource.data.therapistId == request.auth.uid
                    && request.resource.data.therapistId == resource.data.therapistId;
      allow delete: if false;

      match /{sub=**} {
        allow read, write: if signedIn()
          && get(/databases/$(db)/documents/sessions/$(sessionId)).data.therapistId
             == request.auth.uid;
      }
    }

    // Device provisioning (§8.1). Omitting this block does not fail loudly — an unmatched
    // path is simply denied, so the phone's binding writes are rejected with no clue why.
    match /devices/{deviceId} {
      allow read:   if signedIn() && resource.data.therapistId == request.auth.uid;
      allow create: if signedIn() && request.resource.data.therapistId == request.auth.uid;
      allow update: if signedIn()
                    && resource.data.therapistId == request.auth.uid
                    && request.resource.data.therapistId == resource.data.therapistId;
      allow delete: if false;
    }
  }
}
```

Two properties worth noting: **no client can ever change `therapistId`**, and **nothing is
deletable from a client** — erasure is a deliberate, audited operation, not an accidental one.

### 6.2 Realtime Database

```javascript
{
  "rules": {
    "sessionIndex": {
      "$sessionId": {
        ".read":  "data.child('therapistId').val() === auth.uid",
        ".write": "auth != null && newData.child('therapistId').val() === auth.uid"
      }
    },
    "live": {
      "$sessionId": {
        ".read":  "root.child('sessionIndex').child($sessionId).child('therapistId').val() === auth.uid",
        ".write": "root.child('sessionIndex').child($sessionId).child('therapistId').val() === auth.uid"
      }
    },
    "commands": {
      "$sessionId": {
        ".read":  "root.child('sessionIndex').child($sessionId).child('therapistId').val() === auth.uid",
        ".write": "root.child('sessionIndex').child($sessionId).child('therapistId').val() === auth.uid"
      }
    },
    "presence": {
      "$deviceId": {
        ".read":  "auth != null && data.child('therapistId').val() === auth.uid",
        ".write": "auth != null && newData.child('therapistId').val() === auth.uid"
      }
    }
  }
}
```

Both rule sets are published. As with Firestore, an unmatched RTDB path is denied rather than
open — which is the right default, but means a missing block presents as a broken client.

---

## 7. Session lifecycle across all four components

```
DESKTOP                    FIRESTORE / RTDB              PHONE                    WATCH
───────────────────────────────────────────────────────────────────────────────────────
select patient
create session      ──▶  sessions/{id} status=created
                         sessionIndex/{id}
set active session  ──▶  therapists/{tid}.activeSessionId ──▶ phone binds to session

press "Calibrate"   ──▶  commands/{id} CALIBRATE      ──▶ consumes   ──▶ /cmd CALIBRATE
                                                                          resting capture (§3.4)
                                                          receives   ◀── /ppg + /calibration
                                                          beat detection
                         sessions/{id}.baseline       ◀── writes baseline
                         live/{id}/status=ready       ◀──
baseline + charts   ◀──

press "Start"       ──▶  commands/{id} START          ──▶ consumes   ──▶ /cmd START
                                                                          PPG + HR streaming
                                                          analysis 1/s
                         live/{id}/sample     (1/s)   ◀──
                         live/{id}/waveform   (1/s)   ◀──
live charts         ◀──
                         sessions/{id}/alerts         ◀── on breach
                         live/{id}/lastAlert          ◀──
alert + actions     ◀──
                         sessions/{id}/sampleChunks   ◀── every 30 s

press "Pause/Stop"  ──▶  commands/{id} PAUSE|STOP     ──▶ consumes   ──▶ /cmd PAUSE|STOP
                         sessions/{id}.summary        ◀── SessionSummary
                         sessions/{id}.status=stopped ◀──
                         live/{id} removed            ◀──
report              ◀──
```

The phone is the **only writer of biometric data**; the desktop only ever writes commands. This
matters because the phone is the sole component holding the complete data set — a
desktop-authored record would have silent gaps whenever it was disconnected or opened late.

Note that **every therapist action in the diagram happens on the desktop**. The phone appears
only as a relay: it consumes commands, drives the watch, and publishes results. Nobody touches
it during a session. See §8 for what that requires.

---

## 8. Headless phone operation

**The therapist never touches the phone.** It is deployed once, then runs unattended as a relay
between the watch and the cloud. Every clinical action — calibrate, start, pause, resume, stop,
adjust intensity — originates on the desktop.

This is the right division: the phone is infrastructure, the desktop is the instrument. But it
removes the fallback of walking over and tapping the screen, so four mechanisms become
essential rather than optional.

### 8.1 Provisioning — signing in without touching the phone during use

The phone still needs an authenticated identity to write to the record. It is bound **once, at
deployment**, and never again:

```
devices/{deviceId}                       ← Firestore
    therapistId, label, boundAt, appVersion, model
    lastSeenAt, watchConnected
```

Firebase Auth persists its session across restarts indefinitely, refreshing tokens silently, so
a single sign-in at deployment is durable. Two ways to perform that binding:

1. **One-time sign-in on the phone at deployment** — simplest, and consistent with "installed
   and deployed". The therapist enters credentials once when setting the device up.
2. **Pairing code** *(preferred where the phone is shared or clinic-owned)* — the phone displays
   a short code on first launch, the therapist enters it in the desktop, and a Cloud Function
   mints a custom token binding the device to that therapist. No password is ever typed on the
   phone.

Either way, after binding the phone is never interacted with again.

### 8.2 Presence — the desktop must know the phone is alive

With nobody watching the phone, a therapist pressing "Calibrate" against a dead phone would see
nothing happen and have no idea why. Presence is therefore explicit, using RTDB's
`onDisconnect()`, which the server executes when a client drops:

```
presence/{deviceId}
    therapistId   : string               ← written first; the RTDB rule authorises against it
    online        : true                 ← set on connect
    lastSeenAt    : serverTimestamp
    watchReachable: true | false         ← from CapabilityClient discovery
    watchState    : "IDLE" | "ACTIVE" | …
    sensorError   : string | null
```

`therapistId` is not optional and must be written **before** anything else on the node: RTDB
rules have nothing else to authorise this path against, so a presence node without it is
unwritable even by its own owner. Writing it first also lets the later `onDisconnect()` write —
which touches only `online` and `lastSeenAt` — still satisfy the rule by inheriting it.

`watchReachable` is polled every 30 seconds rather than pushed, because the Data Layer offers
no "watch went away" callback.

`onDisconnect()` sets `online: false` even if the phone loses power or crashes, because the
server performs the write. The desktop **disables the session controls and shows why** whenever
the phone is offline or the watch is unreachable — rather than letting the therapist issue
commands into a void.

### 8.3 Command acknowledgement — commands are a protocol, not a fire-and-forget write

A one-way command write is not good enough when nobody can check the phone. Commands carry
explicit state so the desktop can distinguish "not delivered" from "delivered but failed":

```
commands/{sessionId}/{commandId}
    target      : PHONE | VR
    type        : CALIBRATE | START | PAUSE | RESUME | STOP      ← PHONE
                | DECREASE_INTENSITY | INCREASE_INTENSITY        ← VR
    issuedAt, issuedBy
    status      : pending | acknowledged | completed | failed
    acknowledgedAt, completedAt
    error       : string | null
```

`target` exists because **this node has more than one consumer**. The phone drives the watch;
the VR application takes intensity changes from the same place. Each consumer acts only on
commands addressed to it and stays silent on the rest.

Without it, a consumer would acknowledge work it never performed — the phone reporting
`completed` for a command only Unity can carry out is worse than not answering, because the
desktop has no way to know it is being told something untrue. A command explicitly targeted at
a device but carrying an unrecognised type **is** failed, so a genuine mistake surfaces rather
than hanging in `pending`.

Flow: desktop writes `pending` → phone acknowledges on receipt → phone reports `completed` or
`failed` with a reason. The desktop shows the command as in-flight, and if no acknowledgement
arrives within a timeout it reports **"the phone did not respond"** rather than silently
appearing to have worked.

`status` also makes commands idempotent on reconnect: a phone that restarts mid-command can see
what was already acknowledged instead of replaying it.

### 8.4 Staying alive — the phone app must not be killed

An unattended Android app in the background *will* be suspended or killed. Three requirements:

| Requirement | Mechanism |
|---|---|
| Survive backgrounding and screen-off | The phone needs **its own foreground service** (type `connectedDevice`), separate from the watch's health service |
| Survive a reboot | `BOOT_COMPLETED` receiver that restarts the service and re-binds |
| Survive Doze and OEM battery management | Request battery-optimisation exemption at deployment; document per-vendor settings, which are notoriously aggressive |

Implemented, with two platform constraints found on hardware rather than in documentation:

**A `connectedDevice` service will not start without a prerequisite permission.** Android 14
requires one of a fixed list alongside `FOREGROUND_SERVICE_CONNECTED_DEVICE`. The app declares
`CHANGE_NETWORK_STATE`, a normal permission needing no runtime grant — unlike the `BLUETOOTH_*`
alternatives, which would add a prompt for a capability this app never otherwise uses. Without
it `startForeground` throws `SecurityException`, and because the service is started early in
`MainActivity.onCreate` the whole launch dies with it, presenting as "app keeps stopping" with
no visible error.

`connectedDevice` is also the right type for a second reason: Android 15 blocks several types,
`dataSync` among them, from starting at `BOOT_COMPLETED` — exactly when an unattended phone
must come back on its own.

**`BOOT_COMPLETED` does not arrive until the device is first unlocked.** `LOCKED_BOOT_COMPLETED`
reaches only `directBootAware` components, and marking the receiver so would not help: Firebase
Auth's persisted session lives in credential-encrypted storage that does not exist until unlock,
so the relay could not authenticate before then regardless.

This is a real limit, not a defect. **A clinic phone that reboots overnight stays offline until
someone unlocks it.** That belongs in the deployment notes, and is consistent with §8.5 — the
obligation is to state precisely which faults need a person present, not to pretend otherwise.

The relay service also **owns the sync coordinator**. Starting it from the UI layer would tie
the only writer of biometric data to an Activity's lifetime, which is the assumption this whole
section exists to remove.

### 8.5 Error recovery without physical access

Every failure that previously could be resolved by picking up the phone must now be either
remotely resolvable or reported clearly enough to act on:

| Failure | Handling |
|---|---|
| Watch not reachable | Surfaced via `presence.watchReachable`; controls disabled with an explanation |
| Watch sensor permission denied | `/sensor_error` forwarded to `presence.sensorError` and shown verbatim on the desktop |
| Session wedged | Desktop can issue `STOP`, which resets the phone's state machine |
| Phone unresponsive | Presence timeout; desktop states plainly that the device needs attention |

There is a limit worth stating honestly: **some faults cannot be fixed remotely.** A watch that
has not been granted body-sensor permission, or has run out of battery, requires someone
physically present. The system's obligation is to say precisely which, not to pretend it can
recover from anything.

### 8.6 The phone's own screen

It becomes a **status display, not a control surface** — bound therapist, connection state,
watch state, current session, last error. Useful for deployment and diagnostics, and it means a
glance at the phone answers "is this thing working?" without implying anything should be pressed
on it.

---

## 9. Reliability

**Offline persistence.** Both SDKs are enabled for offline use on the phone
(`FirebaseFirestore.setPersistenceEnabled`, `FirebaseDatabase.setPersistenceEnabled`). A network
drop mid-session queues writes locally and syncs on reconnect, so the clinical record survives
a dropout without any custom buffering.

**Live data is allowed to be lossy; the record is not.** If a live waveform update is missed the
next one arrives a second later and nothing is lost — it is a view. Firestore chunks and the
summary are the record, and those are queued and retried.

**Session recovery.** `sessions/{id}.status` is authoritative. A phone restarting mid-session
reads it and can resume writing rather than orphaning the session.

**Ephemeral cleanup.** `live/{sessionId}` is removed when a session stops, and a scheduled
function sweeps nodes whose session is no longer active — otherwise a crashed phone would leave
live nodes behind forever.

---

## 10. Data protection

You elected to store full patient details, and you are in the EU. Health data is a special
category under GDPR Article 9, so the following are design requirements rather than
nice-to-haves.

| Concern | Design response |
|---|---|
| **Data residency** | Create Firestore and RTDB in an EU region (e.g. `europe-west3`). **This is irreversible after creation** — choose it correctly the first time. |
| Lawful basis | `patients/{id}/consents` records explicit consent, when it was captured and by whom |
| Data minimisation | Identifying fields isolated in `identity/`; ordinary views never load them |
| Right to erasure | Delete `identity/`, retain anonymised clinical/session data, record the erasure |
| Access control | Ownership-based rules; no client-side deletion; ownership changes only via audited function |
| Auditability | `transfers/` and `events/` are append-only and client-unwritable |
| Encryption | TLS in transit and Google-managed encryption at rest by default; CMEK available if required |
| Retention | Define a retention period and a scheduled function that enforces it |

Not yet designed, and required before real patient data: a documented retention period, a
Data Processing Agreement with Google, and a DPIA. These are process, not code, but they gate
going live.

---

## 11. Implementation plan

Ordered so each phase is independently testable, and so nothing depends on the desktop app
existing.

### Phase 1 — Firebase project and authentication ✅ done
- Create the project; **select an EU region**; enable Auth, Firestore, RTDB
- `google-services.json` into `mobile/`; Firebase BOM and dependencies
- Therapist sign-in on the phone; create the `therapists/{uid}` document on first run
- Enable offline persistence for both SDKs
- **Verifiable by:** signing in on the phone emulator and seeing the therapist document appear

### Phase 2 — Firestore data layer ⚠️ partly done
- Kotlin models plus mappers to and from the existing domain types
- `PatientRepository` — **read-only so far** (list by therapist). The phone never creates or
  edits patients; create/update/archive belong to the desktop
- `SessionRecordRepository` (create, update status, chunk samples, write baseline and summary)
- Composite indexes from §3.3 — created
- **Outstanding:** unit tests against the Firestore emulator. Verification so far has been
  against the live project on hardware, which proves it works but not that it stays working

### Phase 3 — Session binding and record writing ✅ done
- Phone binds to `therapists/{uid}.activeSessionId`
- Write baseline on calibration completion
- Batch samples into 30-second chunks; append alerts
- Write `SessionSummary` on stop *(already built and storage-agnostic — this is a mapper)*
- **Verifiable by:** running the existing `-PsimulatedWatch=true` build and inspecting Firestore

### Phase 4 — RTDB live publisher and command consumer ✅ done
- `LiveSessionPublisher` subscribing to the flows the pipeline already exposes
  (`latestSample`, `ppgWaveform`, `getAlerts()`, `sessionPhase`)
- Overwrite `live/{id}/sample` and `waveform` at 1 Hz; downsample the waveform for transport
- Maintain `sessionIndex`; remove live nodes on stop
- Consume `commands/{id}` and map to existing repository calls, transitioning
  `pending → acknowledged → completed | failed` (§8.3)
- **Verifiable by:** the simulated watch driving live nodes, watched in the Firebase console

### Phase 4b — Headless phone operation ✅ done
Required because the therapist never touches the phone (§8). Not optional, and easy to
underestimate.
- Phone foreground service (`connectedDevice`) so the relay is not suspended or killed
- `BOOT_COMPLETED` receiver to restart and re-bind after a reboot
- Battery-optimisation exemption request at deployment
- Presence node with `onDisconnect()`, publishing `watchReachable`, `watchState`, `sensorError`
- Device binding: one-time sign-in, or pairing-code provisioning
- Phone UI reduced to a status display
- **Verifiable by:** killing the phone app and confirming the desktop shows it offline within
  seconds; rebooting the emulator and confirming it re-binds unaided

### Phase 5 — Security rules and tests ⚠️ rules published, tests outstanding
- Rules from §6 for both databases — **published**, and spot-checked in the Rules Playground:
  an owner can read their patient, a non-owner cannot, and no client can rewrite `therapistId`
- Rules unit tests: a therapist cannot read another's patients; no client can change
  `therapistId`; no client can delete
- **Verifiable by:** `@firebase/rules-unit-testing` in the emulator suite

### Phase 6 — Transfer Cloud Function
- Callable `transferPatient` with ownership check, chunked batch, audit entry
- **Verifiable by:** emulator tests including the partial-failure and re-run cases

### Phase 7 — Electron desktop application ⚠️ largely done
Detailed separately in [DESKTOP_ARCHITECTURE.md](DESKTOP_ARCHITECTURE.md), which records the
architecture, the Electron security posture and the per-phase state. Auth, the patient and
session read paths, the live view and full session control are implemented and verified on
hardware; the graph-per-signal report remains outstanding.
- Auth; patient list and patient detail; create session
- Live view subscribing to RTDB — waveform, metrics, alert banners with action buttons
- Session history and report from Firestore
- Transfer UI calling the function
- **Verifiable by:** running end to end against the phone's simulated watch

### Phase 8 *(later)* — Unity
- Subscribes to `commands/{sessionId}` for intensity changes via the Firebase Unity SDK
- Never talks to the desktop directly; Firebase mediates

### Suggested sequence

Phases 1–4 give a phone that publishes everything a desktop would need, verifiable in the
Firebase console before any desktop code exists. Phase 5 should not be deferred — writing rules
after the fact tends to mean loosening them to fit code that was written without them.

**That position held.** Phases 1–4b are done and were verified end to end on hardware — a real
watch, a real phone, and the Firebase console as the only observer. The rules were written and
published before the code that depends on them, and nothing had to be loosened to make the
client work.

What the desktop can now rely on existing: `sessions` documents with baseline and summary,
`sampleChunks` for history, `alerts`, `events`, the `live/{sessionId}` channel at 1 Hz,
`commands/{sessionId}` with acknowledgement states, and `presence/{deviceId}`.

The honest gap is automated tests. Everything has been verified by observation, once. Phase 5's
emulator suite and Phase 2's unit tests are what turn that into something that stays true.

---

## Appendix — Estimated write volume

For a 30-minute session:

| Target | Writes | Note |
|---|---|---|
| RTDB `live/…/sample` | 1,800 | overwrites, constant size |
| RTDB `live/…/waveform` | 1,800 | overwrites, ~250 values each |
| Firestore `sampleChunks` | 60 | 30-second batches |
| Firestore `alerts` | typically < 20 | de-duplicated by hysteresis |
| Firestore session doc | ~6 | status transitions, baseline, summary |

Roughly **90 Firestore writes** per session for the durable record. The live traffic sits in
RTDB, which is billed on bandwidth rather than per operation — which is precisely why the split
is worth its extra configuration.

# React ↔ Unity integration — therapist controls

How the React app drives the headset and reads it back. The database schema is the existing
fixed one — no new paths. Verified working end-to-end from the Unity side on 2026-08-17
(Editor against the live `vretmonitoring` DB).

## The contract in one paragraph

A therapist button press is **one push to `/commands/{sessionId}`** — an event, not a state
flag. Unity acknowledges it (`acknowledgedAt`), executes it, and marks it
(`completedAt` + `status: "completed"`). Unity reports its state to **`/live/{sessionId}/vr`**
(batched, ≤ 2 writes/s) — the UI renders *that*, never its own optimistic state. Do not write
"current state" flags (e.g. `playing: true`) anywhere: a flag survives disconnects and would
replay on reconnect; commands are staleness-guarded and deduplicated instead.

## Prerequisites per session

1. `/sessionIndex/{sessionId}/therapistId` = the therapist's `auth.uid`.
   **The `commands` and `live` security rules key off this entry — without it every
   read/write on those paths is PERMISSION DENIED.** Create it when the session is created.
2. `/vrLink/{vrDeviceId}` = `{ sessionId, therapistId, updatedAt }` — tells the headset which
   session to attach to. The headset shows its `vrDeviceId` on the debug overlay while idle,
   and re-attaches automatically if this node changes.
3. The `vrLink` rules block (added 2026-08-17 — see the Rules tab): therapist can read/write
   their own device links; an unlinked node is readable by any authenticated therapist so the
   headset can listen before being linked.

## One-time setup per session (do this before any button works)

`sessionId` is chosen by React (any string key — however the existing app names sessions).
`vrDeviceId` is shown on the headset's debug overlay while it idles — there is no way to
list devices from React (the `presence` rules only allow reading a device you already know),
so the id is entered/configured on the React side once per headset.

```js
import { getDatabase, ref, update, serverTimestamp } from "firebase/database";
import { getAuth } from "firebase/auth";

const db = getDatabase();
const auth = getAuth();

/** Registers the session (rules for /commands and /live key off this entry) and
 *  points the headset at it. Call when the therapist starts a VR session. */
export async function attachVrSession(sessionId, vrDeviceId) {
  const uid = auth.currentUser.uid;
  // Order matters: sessionIndex FIRST (it gates the other paths), then the link.
  await update(ref(db, `sessionIndex/${sessionId}`), { therapistId: uid });
  await update(ref(db, `vrLink/${vrDeviceId}`), {
    sessionId,
    therapistId: uid,
    updatedAt: serverTimestamp(),
  });
}
```

The headset re-attaches automatically within seconds of `vrLink` changing — no restart
needed on the Unity side.

## The five buttons (Firebase JS v9 modular)

```js
import { getDatabase, ref, push, serverTimestamp } from "firebase/database";
import { getAuth } from "firebase/auth";

const db = getDatabase();
const auth = getAuth();

const MAX_FLOOR = 20; // TODO: read from wherever the floor count ends up configured —
                      // the tower has 21 levels (0–20) per the current plan.

function sendVrCommand(sessionId, type, extra = {}) {
  return push(ref(db, `commands/${sessionId}`), {
    type,                        // "START" | "STOP" | "PAUSE" | "RESUME" | "TELEPORT"
    target: "VR",                // Unity ignores anything else
    issuedAt: serverTimestamp(), // see "Staleness" below — do NOT hand-build this
    issuedBy: auth.currentUser.uid,
    status: "pending",
    ...extra,                    // TELEPORT's { floor } rides in here
  });
}

// Buttons:
const onPlay   = () => sendVrCommand(sessionId, "START");
const onPause  = () => sendVrCommand(sessionId, "PAUSE");
const onResume = () => sendVrCommand(sessionId, "RESUME");
const onStop   = () => sendVrCommand(sessionId, "STOP");

// +floor / −floor: compute from the LIVE floor (the /live subscription below), clamp,
// send an ABSOLUTE floor. Unity has no notion of relative moves.
const onFloorUp   = (liveFloor) => sendVrCommand(sessionId, "TELEPORT", { floor: Math.min(liveFloor + 1, MAX_FLOOR) });
const onFloorDown = (liveFloor) => sendVrCommand(sessionId, "TELEPORT", { floor: Math.max(liveFloor - 1, 0) });
```

Notes for the implementer:
- "Play" maps to **START** and is also the resume-from-stopped action; **RESUME** only
  resumes from **PAUSE**. If the UI has a single play/pause toggle, choose START when
  `appState === "idle"` and RESUME when `appState === "paused"`.
- Disable +floor/−floor while `appState !== "running"` (Unity will still execute a TELEPORT
  while paused/idle in the current build, but the UX shouldn't offer it).
- If the app uses the Firebase **compat** (v8-style) API, the equivalents are
  `firebase.database().ref(...).push({...})` and
  `firebase.database.ServerValue.TIMESTAMP` for `issuedAt`.

## Reading the headset back

```js
import { onValue } from "firebase/database";

onValue(ref(db, `live/${sessionId}/vr`), (snap) => {
  const vr = snap.val(); // { appState, currentFloor, inElevator, lastSeenAt, batteryPercent }
  // Render THIS. appState: "idle" | "running" | "paused".
  // batteryPercent === -1 means the device doesn't report battery.
});

onValue(ref(db, `presence/${vrDeviceId}`), (snap) => {
  const p = snap.val(); // { online, lastSeenAt, therapistId, deviceType }
  // online flips false server-side (onDisconnect) when the headset loses network.
});
```

Per-command feedback: subscribe to the command you pushed (`push()` returns its ref) and
watch `acknowledgedAt` / `completedAt` / `status` fill in — that is the delivery receipt.
`status` values Unity writes: `"completed"`, `"skipped_stale"`, `"error"` (+ `error` message).

## Staleness — the rule that will bite if ignored

Unity **refuses any command whose `issuedAt` is more than 60 seconds old at receipt** and
marks it `skipped_stale`. This is a patient-safety rule (a delayed "teleport to floor 12"
executing after the headset reconnects is exactly what must never happen) and Unity will not
loosen it. Consequences for React:

- Use `serverTimestamp()` for `issuedAt` — never the laptop clock.
- Buttons must not queue offline: if the write hasn't reached the server within a minute
  (offline persistence, retry queues), the command will land stale and be skipped. Disable
  the controls when the RTDB connection is down (`.info/connected`) rather than queueing.
- A skipped command is visible: `status: "skipped_stale"`. Surface it to the therapist —
  "command not executed" — do not silently retry with the same entry. A fresh press = a
  fresh push with a fresh `issuedAt`.

## Dedup

Unity persists the keys of completed/skipped commands on-device; a restarted headset never
re-executes them. Never rewrite or reuse an existing command entry — one press, one push,
one new key.

## Definition of done for the React side

Working against a headset (or the Unity Editor in Firebase mode) attached to the session:

1. Pressing each button creates a `/commands/{sessionId}` entry that gains `acknowledgedAt`
   and then `completedAt` + `status: "completed"` within ~1 s.
2. The UI's play/pause/floor display comes from `/live/{sessionId}/vr` (`appState`,
   `currentFloor`) — not from what was last pressed. Kill the headset's network and the UI
   must show it stale/offline (`presence.online === false`, `lastSeenAt` frozen).
3. A command that lands with `status: "skipped_stale"` is surfaced to the therapist as
   "not executed", never silently retried.
4. +floor from the top floor and −floor from floor 0 do nothing (clamped before sending).

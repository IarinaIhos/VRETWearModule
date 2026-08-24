# WebRTC patient video (VIDEO CONTRACT v1) — console side

The therapist console receives the headset's view over a **peer-to-peer WebRTC connection on
the clinic LAN**. Firebase RTDB carries **only signalling JSON** under `webrtc/{sessionId}`;
video data never touches Firebase. The implementation lives entirely in
`desktop/src/renderer/src/video/` — `PatientView.tsx` plus its two hooks and the signalling
adapter.

## Security rules addition — deploy before anything works

The RTDB ruleset is managed in the Firebase console (project `vretmonitoring`), not in this
repo. Unruled paths **deny by default**, so until this block is published every signalling
read and write is refused and the panel sits at "Connecting…" forever.

Add `"webrtc"` as a top-level key alongside the existing `sessionIndex` / `commands` / `live`
blocks (Realtime Database → Rules → Publish):

```json
"webrtc": {
  "$sessionId": {
    ".read":  "root.child('sessionIndex').child($sessionId).child('therapistId').val() === auth.uid",
    ".write": "root.child('sessionIndex').child($sessionId).child('therapistId').val() === auth.uid"
  }
}
```

Both the console and the Unity headset authenticate as the therapist account, so this rule
admits exactly the two intended peers. The `recordingLog` audit path lives under the same
`webrtc/{sessionId}` node and is covered by the same rule.

## Non-negotiables encoded in the module

- **ICE**: exactly one public STUN (`stun:stun.l.google.com:19302`), **never a TURN server** —
  a relay would route therapy video through a third party. If chrome://webrtc-internals ever
  shows a `relay` candidate pair, that is a bug by definition (the dev diagnostics line in the
  panel flags it in red).
- **Staleness is frame-driven**: the STALE overlay fires when no frame has arrived for 2 s,
  via `requestVideoFrameCallback` (getStats `framesDecoded` fallback). `connectionState` and
  Unity's `videoStreaming` flag are shown as secondary pills only — both can lie over a frozen
  picture.
- **Supersession**: every signalling message carries a `negotiationId`; anything not matching
  the current one is ignored. Restart = a fresh UUID written to `/request`. That is the whole
  staleness rule for signalling.
- **Sender-side diagnostics (temporary)**: while the Quest no-RTP investigation is open,
  Unity publishes a stats line to `live/{sessionId}/vr/videoDebug`
  (`src:<captured>f@<fps> … enc:<encoded> sent:<sent> bytes:<sent> … pc:<state>`). The panel
  shows it in the dev diagnostics line (`tx …`) and in the "connected, but no video" overlay
  ("headset reports: …"): `src:0` means the headset's capture is dead, `src>0 enc:0` means
  its encoder is; both advancing while the picture is missing points back at this receiver.
  Null on builds without it; remove the display when the Unity side retires the field.
- **Recording is local-only and consent-gated**: enabled only while video is live, behind an
  explicit per-session confirmation that names the patient-consent requirement, never
  remembered across sessions, never auto-started. The `.webm` is saved to local disk
  (`vret_{sessionId}_{timestamp}.webm`); forced stops (stale, restart, unmount) stop **and
  save**. Only metadata (`startedAt`, `stoppedAt`, `byUid`) is written to
  `webrtc/{sessionId}/recordingLog`. No cloud upload of video, ever — that would be a separate
  consented feature with a data-processing agreement behind it.

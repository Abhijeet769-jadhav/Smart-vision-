# Product and interaction
Use Ray-Ban Meta as the experience reference for discreet everyday eyewear, quick controls, audio-first interaction and clear capture awareness [01 in sources]. SmartVision has its own hardware and mobility purpose. Do not assume Meta hardware, cloud services, built-in speakers, a wake word or commercial reliability.

Keep Home, Devices, Navigate and Test. Retain native accessibility labels, focus order and readable status. No custom AI preferences, decorative dashboards or simulated connections. About existed at baseline. Avoid expanding it.

## Experience checks
1. Start assistance from Home. Confirm camera and sensor availability separately. A connected hotspot alone cannot establish readiness.
2. With phone pocketed, communicate meaningful changes and connection loss briefly. Avoid constant narration. Stop must be easy from notification and app.
3. Voice destination opens walking navigation. Keep assistance independent. Test missing Maps, denied microphone and lost earbuds.
4. Make capture and diagnostic recording visible. Default to ephemeral processing. No automatic upload.

Prototype scope excludes independent road crossing, guarantees for glass or drop-offs and autonomous path clearance. Retain established mobility aids and supervised evaluation.


# Worked walking experience examples
These are expected behaviors for development and bench validation. Spoken phrases below are illustrative. They must be backed by fresh measurements, tested commands and supported OS behavior. Do not claim live Maps turn instructions unless the app actually receives them.

## Example A: Start a walk
**User:** “Navigate to the library.”

**SmartVision should:** confirm the recognized destination briefly; ask for clarification if ambiguous; start the user-approved assistance session; check the configured camera/sensor feed and earbuds; then launch Google Maps walking navigation. If a required sensor is unavailable, say so before the user relies on assistance. Do not imply SmartVision selected a route unless it actually did.

**Illustrative response:** “Starting obstacle assistance. Opening walking directions to the library.”

## Example B: Normal walking
The scene has no relevant obstacle in the tested walking corridor. Continue Maps audio and keep SmartVision quiet. Do not narrate every person, car, bench or traffic sign. A quiet system is not a declaration that the path is safe.

## Example C: Relevant obstacle with reliable depth
A chair is in front of the user; the calibrated camera/depth association is fresh, unambiguous and passes validation.

**Illustrative response:** “Obstacle ahead, 1.2 metres.”

The object label can be omitted when uncertain. Use metres only when depth validity and association support that number.

## Example D: Side obstacle
A depth zone shows a nearby obstacle on the wearer’s left. Camera orientation, ToF orientation and mapping have been physically checked.

**Illustrative response:** “Obstacle on your left, 0.8 metres.”

If left/right calibration has not passed, do not use a directional phrase. Report a non-directional obstacle warning or mark the sensor alignment as unverified.

## Example E: Urgent hazard
A fresh depth sample meets the validated critical condition. Do not wait for the next YOLO inference to announce an independently supported urgent ToF hazard.

**Illustrative response:** “Stop. Obstacle ahead.”

An urgent event may interrupt routine Maps or SmartVision speech. Do not fabricate the object identity or distance.

## Example F: Repeated unchanged detection
The same non-critical obstacle remains in view with no meaningful change in risk, position or distance. Announce once, then suppress repeats. If it moves into the user’s path or risk increases, issue an updated warning. When it clears, expire its hazard state without announcing that the route is clear.

## Example G: Ambiguous objects
A person is behind a close narrow pole in the same ToF region. The regional minimum cannot establish the person’s distance. Do not say “person, 0.8 metres.” The ToF may still support a separate “Obstacle ahead” warning if its validity checks pass.

## Example H: Sensor loss or data delay
Sensor HTTP requests fail or measurements are stale. Do not reuse old close ranges as live values. State that obstacle assistance is degraded or unavailable, stop producing unsupported directional/distance guidance, and provide a clear recovery status when fresh data resumes. Never translate missing data to “no obstacle.”

## Example I: Maps and obstacle speech overlap
Maps gives an external turn instruction while SmartVision detects a critical obstacle. The app can prioritize its own TTS and manage Android audio focus; it cannot guarantee control over every external Maps utterance. Validate this with the actual phone and earbuds. Report overlap if it occurs.

## Example J: Stop
The user taps Stop in the app or its foreground notification. Stop the whole assistance session, clear its queued speech, stop owned camera/sensor processing, and remove the notification. Verify no later “stop” warnings are spoken after shutdown.

## Example K: Voice command unavailable
If speech recognition is unavailable, mishears the destination or lacks permission, explain briefly and offer the destination field. Do not silently start a different destination. Prefer supported on-device recognition when available.

## Acceptance examples
- Quiet scene: zero repeated non-critical announcements in a defined test window.
- Same stationary hazard: one initial alert and no repeated alert until meaningful state change.
- Correctly calibrated left/centre/right targets: expected side matches ground truth across repeat trials.
- Ambiguous depth: no object-specific numeric distance.
- Fresh critical ToF: warning path is independent of YOLO completion.
- Stale input: no confident current distance or “clear path” statement.
- Stop: no assistance processing or queued session speech continues.
- Maps: walking handoff and concurrent assistance are tested on the actual phone; no claim of Maps turn-by-turn awareness without an actual supported integration.

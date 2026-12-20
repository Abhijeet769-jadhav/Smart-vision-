# Field evidence and deployment readiness

Updated 19 December 2026. This is an evidence-informed test plan. Published paper performance does not transfer to SmartVision: sensor stack, model, users, environment and outcomes differ.

## Relevant published evidence

| Source | What it reports | How SmartVision should use it | Limits |
|---|---|---|---|
| [Consumer Reports: Lachi tests Ray-Ban Meta](https://www.consumerreports.org/electronics/emerging-technology/can-ray-ban-meta-ai-glasses-guide-the-blind-a6400488928/) | First-person travel use, scene descriptions and signs; a consumer evaluation, explicitly not a formal product evaluation. Reports practical limitations. | Include daily-use, signage, setup, usability and failure reporting in studies. Ask blind/low-vision testers what guidance is useful. | N=1 reported experience, not benchmark data or controlled navigation trial. |
| [AFB AccessWorld review](https://www.afb.org/aw/fall2025/meta-glasses-review) | Review reports inconsistent or incorrect descriptions and directions, and says the device is not reliable navigation or a replacement for O&M tools. | Treat direction correctness as a safety-critical metric independent of recognition accuracy. Test contradictory and repeated outputs. | Review of a consumer product, not a SmartVision comparison trial. |
| [Jeong et al., 2025, outdoor XR mobility system](https://www.mdpi.com/2079-9292/14/3/425) | YOLO-based system evaluated along a 3.3 km outdoor route; reports average processing and memory figures, notes low-light limitations and need for broader testing with visually impaired participants. | Add repeated routes, lighting strata, processing/memory measurements and visually impaired co-design. | Different glasses, sensors and software. Reported numbers are not SmartVision targets or expected results. |
| [EchoSee study](https://pmc.ncbi.nlm.nih.gov/articles/PMC11351581/) | Experimental metrics include per-frame pose, obstacle ground truth and contact counts to reconstruct paths. | Record synchronized trajectories and contacts/near contacts where ethical, with independent ground truth. | Different phone-based system and study protocol. |
| [Smart guiding glasses, IEEE, 2017](https://ieeexplore.ieee.org/document/8103374/) | Indoor prototype uses multiple sensors and directional auditory cues, including experiments with users. | Test cue comprehension, sensor complementarity and structured indoor scenarios. | Older, different depth/ultrasonic hardware and device. |
| [Clinical validation, 2026](https://www.sciencedirect.com/science/article/pii/S0141938226000636) | Abstract reports 24 blind and 52 blindfolded sighted participants using RGB-D plus tactile feedback across static/dynamic obstacles and routes. | Separate participant groups, usability, static/dynamic obstacles, narrow passages and direction changes. | Different modality/hardware. Read full method and ethics before borrowing protocol. |
| [Ray-Ban object-reaching comparison, 2026](https://www.sciencedirect.com/science/article/pii/S0141938226000533) | Abstract reports object-reaching tasks and notes Ray-Ban sometimes gave wrong directions despite correct recognition. | Score direction/position separately from class accuracy; include wrong-direction rate and task completion. | Object reaching is not outdoor walking. Verify full paper protocol before using measures. |

These sources provide protocols and cautionary lessons, not an identified publicly downloadable, licensed dataset of synchronized Ray-Ban camera, depth and IMU data. No such dataset was verified in this review. Do not claim Meta's internal validation data is available.

## Public data versus SmartVision data

COCO is useful for general object class pretraining/benchmarking, but it does not provide SmartVision's paired 8x8 ToF values, glasses mounting geometry, hotspot delays, sensor clock alignment, or real warning outcomes. Generic driving datasets also differ in camera height, perspective, motion, labels and safety task. Use them only for the narrow subtask their license and schema support. Verify dataset terms, consent and provenance before using any external images.

The most valuable data for this project is paired capture from the actual OV3660, ToF and IMU installation, with measured target positions, timestamps, environmental conditions and independently reviewed expected alerts. Do not start model training as the first fix. Determine whether the existing failures originate in transport, orientation, calibration, association, risk logic, or speech first.

## SmartVision data collection protocol

1. **Freeze and label a build.** Log app commit, APK hash, model asset hashes, firmware hash, phone variant/OS, battery configuration and hotspot setup.
2. **Calibrate bench scene.** Define wearer-relative left/right, camera mirror state, ToF grid ordering, measured lens/aperture offsets and reference distance. Use non-human targets initially.
3. **Record synchronized streams.** For each frame/sample record monotonic receive time, firmware acquisition time/sequence if present, JPEG frame ID, 64 raw distances and per-zone status, raw IMU values/units, network duration, decode/inference/fusion/decision/audio timestamps. Mark missing acquisition timestamps as unknown.
4. **Add independent ground truth.** A separate observer records target class, side, measured range, relevant walking corridor, motion, expected warning and actual speech. For calibration, use marked floor/grid positions and a measured tape/laser reference. Do not derive ground truth from the app under test.
5. **Cover scenarios.** Empty corridor, wall, chair, chair leg/pole, person behind near object, same-region multiple objects, left/centre/right, diagonal entry, head turn, retreat, moving target, low light, glare, outdoor clutter, Wi-Fi distance/dropout, stale/frozen payload, disconnected earbuds, Maps overlap. Do not expose participants to hazardous obstacles.
6. **Repeat and hold out.** Repeat each scenario across trials, route sections and sessions. Keep a held-out session/route for final evaluation. Avoid splitting adjacent video frames between tuning and test sets, which leaks near-duplicate scenes.
7. **Protect participants.** Begin with fixed tests and sighted safety observers. Involve blind/low-vision users as paid, informed co-designers only with ethics/supervision and established mobility aids. Never ask them to walk an unvalidated route or remove their cane/guide dog. Obtain consent before image capture and blur/delete bystanders. Encrypt, limit retention and provide deletion.
8. **Version every run.** Store consent state, scenario protocol, ground-truth annotation version and code/model/firmware hashes with each session. Mark unusable/ambiguous labels and exclude them transparently.

## Report metrics separately

### Perception and fusion
- Detection precision/recall by class, distance band, lighting and scenario; confusion matrix and missed hazard count.
- Direction accuracy and wrong-direction rate, with denominators.
- Correct object-depth associations, incorrect associations, abstentions and distance absolute error/percentiles.
- ToF valid-zone rate, range error, frozen-data detection and recovery time.
- Track ID switches, fragmentation and recovery after occlusion.

### Decisions and speech
- Critical hazard miss rate, false critical alerts per minute, warning lead distance/time, duplicate speech count, stale alert count and escalation delay.
- Speech understandability, words per alert, interruption success and audio overlap.
- Evaluate silence in a scene with no detected hazard separately from claims about path safety.

### System and user experience
- p50/p95/max receive-to-decision and end-to-audible latency; report acquisition-to-audible only if clocks are synchronized.
- Camera FPS, unique ToF sample rate, HTTP duration, packet loss (unknown if no counters), sensor age, Wi-Fi freezes/recovery.
- PSS/RAM, CPU, thermal state, battery change and stability duration.
- Task completion, setup success, usability feedback and adverse events, reported separately by participant group and route.

Always give counts and confidence intervals where appropriate. Aggregate accuracy can hide a dangerous wrong-direction class. A 3.3 km route or high object accuracy in another paper does not prove SmartVision is ready.

## Readiness gates

### Gate 1 — Bench reliability
Fix lifecycle Stop, stale distance, stationary payload handling and wrong clock assumptions. No stale range may be announced as current. Direction mapping must pass pre-registered repeated left/centre/right tests. Notification Stop must terminate its session.

### Gate 2 — Controlled supervised trials
Use fixed, soft obstacles and a safety observer, then instrumented routes with an observer and a spotter. Require zero missed pre-defined critical bench hazards and zero unsupported confident direction/range in the held-out set before widening supervised trials. Document every false positive and false negative. These are project gates, not certification.

### Gate 3 — User-centered evaluation
Obtain institutional/ethics review as applicable. Co-design with blind/low-vision participants and an orientation-and-mobility professional. Provide informed consent, stop controls, safe route, trained guide, established mobility aid, emergency plan and adverse-event logging. Evaluate whether cues help or distract and how Maps speech competes.

### Gate 4 — Deployment readiness review
Review representative devices, thermal/battery endurance, hotspot coverage and reconnection, accessible setup, privacy, support, known limitations, release rollback and incident response. Keep the product described as an experimental supplement until evidence and regulatory review support stronger claims. Passing internal gates does not equal clinical validation, certification or a guarantee of safe independent walking.

## Training and tuning policy

- First test existing model outputs on labeled SmartVision sessions. Fix preprocessing, mirrored coordinates, stale frames, class filtering or sensor calibration before retraining.
- If retraining is justified, build a licensed, consented SmartVision-specific dataset with independent annotations. Split by whole person/session/route/environment, not random adjacent frames. Record class balance and low-light/occlusion representation.
- Keep a frozen held-out test set. Report model version, labels, training data provenance, training settings and metrics. Check for regressions in rare but important obstacles and lighting.
- Never convert validation recordings into training data and then report performance on those same examples. Keep participant images private and access controlled.
- Tune one pipeline layer at a time on identical replay, then confirm with a new physical run.

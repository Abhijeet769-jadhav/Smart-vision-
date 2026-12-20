# Autonomous-driving concepts adapted to SmartVision walking assistance

Updated 19 December 2026. Goal: develop the best validated walking-assistance glasses possible with the confirmed hardware. This means useful situational awareness and clear human guidance, not autonomous control or a claim of perfect safety.

## The shared decision pipeline

| Automated-driving concept | SmartVision adaptation | Evidence needed |
|---|---|---|
| Perception | Detect objects and depth zones from camera and ToF | Scene-level precision/recall, range validity, misses |
| Localization/ego motion | Estimate head motion with IMU; phone GPS supports map context | Axis calibration, drift, timing and map accuracy |
| Tracking | Link objects over time; distinguish stable from changing hazards | ID switches, fragmentation, dropouts |
| Sensor fusion | Match a detection only to overlapping calibrated depth coverage | Intrinsics/extrinsics, clock alignment, association errors |
| Prediction | Estimate whether relative motion may intersect the walking corridor | Repeated trajectories, uncertainty, TTC error |
| Planning | For glasses, assess relevance and likely collision, then communicate. Do not steer the person. | Crossings, narrow paths, moving obstacles, abstention behavior |
| Decision / control | Choose remain quiet, announce caution, or urgent warning | False/missed alerts, latency, usability |
| Runtime assurance | Detect stale inputs, overload, network loss, uncertain state | Fault injection, recovery time, correct degraded speech |

A car can brake or steer using its calibrated surround sensors. SmartVision's single forward camera, coarse 8×8 ToF and head-mounted IMU cannot observe the full walking environment. Vehicle map lanes are not equivalent to a person's intended path. Use these concepts as design structure and validation discipline only.

## Open autonomous-driving datasets and suitable use

| Dataset | Useful content | Possible SmartVision use | Not suitable for |
|---|---|---|---|
| [nuScenes](https://www.nuscenes.org/) | 1,000 urban 20-second scenes, 6 cameras, lidar, radar, IMU/GPS, 3D boxes and tracks | Research object categories, temporal tracking, scenario taxonomy, offline vision experimentation | Direct 8×8 ToF calibration; glasses viewpoint; blind pedestrian outcome claims. Dataset terms are non-commercial unless separately licensed. |
| [Waymo Open Dataset](https://waymo.com/open/about/) | Multi-camera/lidar perception, tracks, maps and motion scenarios across geographies | Study pedestrian/cyclist/vehicle behavior, tracking labels and challenging scenes; offline benchmarks | Fitted glasses camera and ToF performance. Dataset terms restrict use to intended research and non-commercial use; inspect exact version terms. |
| [Argoverse 2](https://www.argoverse.org/av2.html) | Sensor, lidar, motion and maps; 3D tracks and interaction-rich scenarios | Study trajectory forecasting ideas and scenario coverage; selected object detection research | Exact wearable viewpoint, cane-level obstacles, zones and walking guidance outcomes. Check dataset terms. |
| [BDD100K](https://bdd-data.berkeley.edu/) | Diverse road video and labels across weather/time | General visual robustness and road-scene object detection experiments | Range/depth association and glasses-specific accuracy. Check annotations and license before use. |
| [CARLA](https://carla.org/) | Configurable simulated cameras/depth/lidar/IMU, controllable actors and ground truth | Software integration tests, repeatable scenario generation, test logic and edge-case exploration | Physical sensor noise, actual Wi-Fi, true lighting/rendering, user outcomes or deployment claims. Mark all simulated results. |

These datasets are complementary sources for narrow research questions, not a ready-made SmartVision training set. Public traffic data is usually recorded from vehicle height, with different focal lengths, vibration, scene distribution and label definitions. Most do not contain the XIAO/OV3660 image paired to the VL53L5CX's exact zone readings, its validity status, this mounting transform, or the resulting speech. Never imply dataset-derived performance is a physical glasses result. Check current licenses, privacy terms, download conditions and commercial permissions before downloading or training.

## How to use public data responsibly

1. Define one task (for example pedestrian bounding boxes in street scenes) and confirm the dataset label matches it.
2. Use public images only for permitted detector pretraining/fine-tuning or qualitative robustness tests. Keep dataset origin, license/version and classes in a manifest.
3. Do not train the range-association engine from vehicle lidar labels as if they were ToF zones. Their sensing geometry and resolution differ.
4. Never use simulated data as evidence of real camera, Wi-Fi, battery or user performance.
5. Build a separate, consented SmartVision dataset for the actual camera/ToF/IMU pair and speaking outcomes. Split by person, route and session. Freeze a held-out test set before tuning.

## SmartVision's own validation dataset

Record, with explicit opt-in and storage controls: app/firmware/model hashes, phone/OS, hotspot, environment and lighting; camera JPEG with receive timestamp and optional true capture timestamp if synchronized; all 64 raw ranges and per-zone validity; IMU raw axes with confirmed units; network timing and reconnects; detections/tracks; fusion decisions and reason codes; risk state; queued and spoken alerts; and independent scene ground truth. Minimize bystander capture, avoid identifiable faces where possible, encrypt data and define retention/deletion. Audio recording is off by default.

Ground-truth annotation per observation should include target type, measured location/range, wearer-relative side, whether it intersects a predefined walking corridor, whether it is moving, relevant changes, expected system response (silence/caution/stop/degraded), and actual audible response. Have an independent observer label outcomes without seeing the app decision where practical. Mark ambiguous ground truth as ambiguous instead of guessing.

## Build the awareness model in stages

### Stage 1 — reliable inputs
Validate firmware sample counters, sensor validity flags, update frequency, camera frame freshness, Wi-Fi latency and recovery. A repeated JSON response is transport success but may not be a new sensor sample. Detect frozen acquisition separately. Confirm the actual mounted IMU identity and units.

### Stage 2 — calibrate viewpoint
Measure wearer-relative left/right, image orientation, ToF row/column orientation, camera intrinsics, distortion and camera-to-ToF rigid transform. Use a checkerboard/known targets and measured positions. Repeat on the fitted glasses. Store calibration provenance and uncertainty.

### Stage 3 — trustworthy perception
Measure detector misses and false positives by class, size, distance, lighting, occlusion and motion. Evaluate track IDs at irregular frame rates. Do not let detection confidence alone assert distance or collision.

### Stage 4 — depth association with abstention
Project calibrated ToF zone footprints to the camera frame. Associate only valid, fresh, temporally compatible zones overlapping the detection. For multiple objects, occlusions or coarse zones, abstain from object-specific distance. Keep separate ToF obstacle warnings where valid.

### Stage 5 — walking relevance and prediction
Begin with a conservative, explicitly defined forward corridor and test its relation to head direction and body direction. Use temporal tracks and depth to determine entry, approach or departure. Compute uncertainty and TTC only when sample timing supports it. Do not invent a free-space map from absent detections.

### Stage 6 — restrained human guidance
Map events to short output: silence for no validated relevant event, caution for a relevant developing risk, stop for validated urgent hazard, degraded status for lost capability. Deduplicate persisting hazards, expire stale speech and allow new urgent hazards through. Say class, side and metres only when each is independently reliable. Keep Maps route guidance distinct from SmartVision's obstacle warnings.

### Stage 7 — closed-loop evaluation
Replay frozen sessions; compare baseline and each candidate. Then run held-out bench and controlled supervised physical trials. Update the issue register and release gates from evidence. Only widen trials when failures are understood and remediated.

## Scenarios inspired by autonomous-driving validation

- Static target, moving wearer; moving target, stationary wearer; both moving.
- Crossing pedestrian from left and right; bicycle/scooter approach; object emerges from occlusion.
- A narrow pole close in front of a person farther away; multiple same-region objects.
- Side object outside path; object moves into corridor; object leaves corridor.
- Head turns while body proceeds; user stops and turns; camera tilt or glasses slip.
- Low light, backlight, glare, shadows, rain-like artifacts, patterned glass and reflective surfaces.
- Narrow doorway, corridor, crowd, outdoor sidewalk, curb, stairs and drop-off as known unsupported/challenge conditions. Use static props and a safety observer; do not treat detected stairs/curbs as validated avoidance.
- Wi-Fi weakening, hotspot internet coexistence, frozen sequence, stale frames, partial ToF invalid zones, sensor reboot, low battery and thermal throttling.
- Maps voice overlapping hazard alert, earbud disconnect, TTS startup delay, notification stop and process recreation.

For each test report scenario count, true positives, misses, false warnings, wrong directions, invalid distance statements, alert latency distribution, recovery and device conditions. Report by scenario strata, not just one aggregate accuracy.

## Proposed project release ladder

| Level | Scope | Exit evidence |
|---|---|---|
| R0 Bench | Fixed hardware, soft targets, log/replay | No stale confident distance; correct stop lifecycle; calibrated direction cases pass |
| R1 Controlled supervised | Marked indoor/outdoor test courses, spotter and established mobility aid | Held-out scenarios, measured false/missed alerts and delay, failure modes documented |
| R2 User-centered study | Ethics review as applicable, orientation-and-mobility professional and blind/low-vision participants | Informed consent, usability, workload, adverse-event protocol, participant feedback |
| R3 Limited pilot | Specific supported device/setup/environment, trained onboarding, support and rollback | Endurance, privacy, field recovery, known limitations and incident process reviewed |
| R4 Deployment review | Product/legal/regulatory/privacy assessment | Claims match evidence; monitoring, updates and support are ready |

No number of benchmark datasets or car-simulator passes alone qualifies the glasses as safe for independent walking. A realistic objective is robust, useful assistance within a defined scope, with clear failure behavior and honest limits—not “perfect glasses.”

## Agent deliverable for each validation cycle

Produce: test objective; build/firmware/model hashes; setup; ground truth; raw logs; per-scenario metrics; error examples; root-cause hypothesis with evidence; smallest candidate change; regression replay; held-out physical result; unresolved risks; and go/no-go recommendation for the next test level.

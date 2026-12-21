# AGENTS.md — Persistent SmartVision Project Rules

## Project Identity
- **Project**: SmartVision V1.0 Functional Prototype
- **Platform**: Native Android (Kotlin, Jetpack Compose, Material 3, MVVM + Clean Architecture, Hilt)
- **Target Users**: Visually impaired pedestrians (experimental assistive aid only — supplements, never replaces, a white cane or guide dog).

## Hard Engineering & Safety Constraints
1. **No Cloud AI Inference**: All computer vision / object detection must run locally on the smartphone (LiteRT / YOLO26n). External AI APIs (Gemini, OpenAI, cloud vision) are strictly prohibited.
2. **Permitted Network Services**: Internet is permitted only for pedestrian walking navigation via official Google Maps Android Intents (`google.navigation:q=<dest>&mode=w`, browser fallback if unavailable). Zero paid routing or map-tile APIs.
3. **Never Fake Real Sensing**: Simulated sensors, simulated camera frames, mock diagnostics, and demonstration routes must be explicitly labeled `SIMULATED` / `DEMO` in UI, logs, and exported reports. Never silently substitute mocks for real hardware.
4. **No Unvalidated Safety Claims**: Never announce a path is "safe" or "clear" solely because no obstacle was detected. Do not claim staircase, pothole, drop-off, or autonomous street-crossing detection.
5. **Preserve Hardware Boundaries**: The hardware teammate owns the XIAO ESP32-S3 Sense electrical circuit, battery wiring, and firmware. Do not invent battery voltage/percentage telemetry when unavailable.
6. **Hardware Lab Separation**: Keep the `Test` tab (Hardware Test Lab) separate from normal walking assistance. Keep engineering diagnostics and deferred recording/replay contracts inside `Test` / `hardwarelab/`.
7. **Accessibility Mandatory**: Minimum 48dp touch targets, TalkBack semantics, non-color status indicators, high contrast, font scaling support, and voice-first workflows.
8. **Secrets & Privacy**: Never commit API keys (`local.properties` is gitignored; document keys in `local.properties.example`). Process camera frames locally without recording video or mic audio by default.
9. **Honest Verification**: Distinguish unit tests, instrumentation/emulator tests, simulated tests, and physical hardware tests. Never claim physical hardware verification without actual hardware testing.

## SmartVision System Context
Read the appropriate documents from `context/` before changing the related system. Start with `00_PROJECT_MASTER_CONTEXT.md`, `12_CURRENT_DEVELOPMENT_STATE.md`, and `14_KNOWN_ISSUES.md`. Read `01_PRODUCT_REQUIREMENTS.md` for UX, `02_HARDWARE_AND_FIRMWARE.md` and `03_SYSTEM_ARCHITECTURE.md` for device/connectivity work, `04_AI_AND_COMPUTER_VISION.md` for detection/tracking, `05_SENSOR_FUSION.md` and `06_ENVIRONMENTAL_INTELLIGENCE.md` for fusion, `07_RISK_AND_DECISION_ENGINE.md` and `08_AUDIO_AND_NAVIGATION.md` for guidance, and `09_PERFORMANCE_CONSTRAINTS.md` plus `10_VALIDATION_PROTOCOL.md` for optimization/testing. Check `11_RESEARCH_AND_REFERENCES.md` for source material and `13_ENGINEERING_DECISIONS.md` before revisiting settled decisions.

The context pack is an engineering guide, not authoritative proof of the current checkout or flashed hardware. Inspect the code, firmware and current git state. Treat the supplied audit and parameter inventory as dated snapshots. Mark facts as reported, code-inspected, proposed, or verified on physical hardware. Never invent sensor measurements, firmware fields, calibration values or test outcomes. Update current state, decision history and risk register when material changes are made.

## Confirmed SmartVision Architecture and Constraints
- **PERMANENT FIXED-FIRMWARE CONSTRAINT:** The existing `Integration_code.ino` firmware on the XIAO ESP32-S3 Sense is **permanently fixed** and **cannot be modified or reflashed**. Do not modify any `.ino` files or flash the ESP32. All remaining improvements, health monitoring, latency reduction, timing, calibration, and contextual intelligence must be implemented exclusively inside the Android application.
- **Primary Hardware Wire Contract (Legacy Wi-Fi Only):**
  - `GET /sensors` → `{ "distance": [64 ints in mm], "ax": float, "ay": float, "az": float, "gx": float, "gy": float, "gz": float }`
  - MJPEG camera at port `81` `/stream`
  - **Do NOT require `sv_version: 2`, `boot_id`, `tof_sequence`, `tof_age_ms`, or `target_status[64]` for basic walking assistance.**
  - Clearly separate Android-side monotonic receive timestamps, HTTP latency, and response sequence counters from hardware acquisition timestamps (which the fixed firmware does not provide). Never fabricate hardware timestamps, sensor validity flags, calibration values, or physical test results.
  - Never classify identical stationary sensor readings as frozen solely because the JSON payloads are identical.
- The camera, VL53L5CX ToF and IMU data are all sent from the XIAO ESP32-S3 Sense to the Android phone over Wi-Fi. Bluetooth is for earbuds/audio, not sensor data.
- Reported endpoints are `http://<host>/sensors` (e.g. `192.168.4.21` or `192.168.55.21` depending on hotspot DHCP) and `http://<host>:81/stream`. Keep the IP configurable.
- All object detection, tracking, fusion and hazard decisions run locally on Android. No cloud AI or paid navigation API.
- Keep the simple Home, Devices, Navigate and Test interface. Preserve native accessibility, including the constraints above. Keep engineering tools and the Calibration Assistant in the Hardware Test Lab (`Test` tab).
- Ray-Ban Meta is a user-experience reference for discreet, audio-first eyewear, not SmartVision hardware or proof of equivalent capabilities.
- Treat YOLO26n assets and current algorithm values as a baseline. Do not alter models, fusion geometry, confidence, TTC, EMA, or Madgwick settings without physical benchmark evidence.

## Validation and Intelligent Guidance
- The user's reported physical problems include repetitive speech, wrong-side or irrelevant obstacle alerts, approximately 2–3 seconds perceived delay, unreliable fusion/navigation, and occasional sensor-data halts. These are symptoms. Diagnose the path from acquisition through spoken alert before assigning causes.
- Use event-based, concise warnings. Suppress needless repetition, discard expired alerts, allow new critical hazards to interrupt, and announce distance only when fresh and reliably associated. Silence does not mean a path is clear.
- Missing, stale or ambiguous sensor data means uncertain/degraded assistance, never confirmed free space. Preserve independent ToF hazard processing where possible.
- Measure latency at each stage using a consistent monotonic clock. Separate Android receive-to-decision latency from true hardware acquisition-to-audible latency when hardware capture timestamps are absent.
- Test at the bench first. Validate left/centre/right mapping, distance, thin obstacles, overlapping objects, head turns, dropouts, recovery, notification Stop, audio and Maps coexistence. Keep walking trials supervised until known false alerts and delays are resolved.
- Recording/replay must be opt-in, bounded, privacy-aware and isolated from live assistance. Identify recorded and simulated data clearly. Never store camera or microphone data by default.
- Report exact commands, device/build, test counts, failures and skipped checks. A passing unit test, emulator run or build does not verify physical hardware or real-world safety.

## Project Experience Reference
For interaction design only, use Ray-Ban Meta as a reference for simple controls, discreet wearable use, quick audio interaction and clear user awareness. Do not copy Meta-specific services, assume its hardware functions, or add a wake word/cloud feature unless separately requested and validated.


## Expected Walking Outputs
Consult `context/01_PRODUCT_REQUIREMENTS.md` section “Worked walking experience examples” before changing prompts, risk decisions, navigation or audio. Treat the examples as expected behavior contracts. Add or update tests for relevant scenarios. Phrases are illustrative; emit numeric ranges and directions only when valid and physically calibrated. No relevant event means silence, never an assertion that the path is clear. Maps supplies its own route guidance unless an actual supported integration provides route data.

## Field Evidence and Deployment Readiness
Read `context/16_FIELD_EVIDENCE_AND_DEPLOYMENT.md` before collecting data, training, field trials or making deployment claims. Use external studies to design methods and scenarios only. Do not treat their results as SmartVision results, copy proprietary data, or call non-matching public datasets training evidence for this hardware.

## Autonomous Driving Concepts Applied to Walking
Read `context/17_AUTONOMY_TO_WALKING.md` before designing environmental awareness, prediction or guidance. Treat an autonomous vehicle as a source of engineering patterns, not a directly transferable product or safety benchmark. Review public dataset license and sensor mismatch before use.

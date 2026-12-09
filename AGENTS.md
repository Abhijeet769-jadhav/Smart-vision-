# AGENTS.md — Persistent SmartVision Project Rules

## Project Identity
- **Project**: SmartVision V1.0 Functional Prototype
- **Platform**: Native Android (Kotlin, Jetpack Compose, Material 3, MVVM + Clean Architecture, Hilt)
- **Target Users**: Visually impaired pedestrians (experimental assistive aid only — supplements, never replaces, a white cane or guide dog).

## Hard Engineering & Safety Constraints
1. **No Cloud AI Inference**: All computer vision / object detection must run locally on the smartphone (LiteRT / YOLOv8n). External AI APIs (Gemini, OpenAI, cloud vision) are strictly prohibited.
2. **Permitted Network Services**: Internet is permitted only for pedestrian GPS routing (OpenRouteService), compliant geocoding, and map tile rendering (MapLibre / OSM-compatible).
3. **Never Fake Real Sensing**: Simulated sensors, simulated camera frames, mock diagnostics, and demonstration routes must be explicitly labeled `SIMULATED` / `DEMO` in UI, logs, and exported reports. Never silently substitute mocks for real hardware.
4. **No Unvalidated Safety Claims**: Never announce a path is "safe" or "clear" solely because no obstacle was detected. Do not claim staircase, pothole, drop-off, or autonomous street-crossing detection.
5. **Preserve Hardware Boundaries**: The hardware teammate owns the XIAO ESP32-S3 Sense electrical circuit, battery wiring, and firmware. Do not invent battery voltage/percentage telemetry when unavailable.
6. **Hardware Lab Separation**: Keep Settings > Developer Mode > Hardware Testing Lab separate from normal walking assistance. Disable disruptive diagnostic commands during active walking assistance.
7. **Accessibility Mandatory**: Minimum 48dp touch targets, TalkBack semantics, non-color status indicators, high contrast, font scaling support, and voice-first workflows.
8. **Secrets & Privacy**: Never commit API keys (`local.properties` is gitignored; document keys in `local.properties.example`). Process camera frames locally without recording video or mic audio by default.
9. **Honest Verification**: Distinguish unit tests, instrumentation/emulator tests, simulated tests, and physical hardware tests. Never claim physical hardware verification without actual hardware testing.

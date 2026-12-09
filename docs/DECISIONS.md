# SmartVision Architectural & Engineering Decisions

## ADR-001: Native Android (Kotlin + Jetpack Compose + Material 3)
- **Decision**: Use native Android with Kotlin, Jetpack Compose, Material 3, MVVM + Clean Architecture, Hilt DI, StateFlow, and Coroutines.
- **Rationale**: Direct access to Android BLE/GATT, `AudioManager` communication device routing, CameraX, LiteRT C++/JNI runtime, `ForegroundService` types, and TalkBack semantics without cross-platform bridge overhead.

## ADR-002: Compile/Target SDK 35, Min SDK 29
- **Decision**: `minSdk = 29` (Android 10), `compileSdk = 35`, `targetSdk = 35`.
- **Rationale**: Matches installed Android SDK 35 and satisfies the minimum API 29 requirement while supporting modern BLE/audio/foreground service permissions cleanly.

## ADR-003: Interchangeable Hardware & Simulation Providers
- **Decision**: Define `SensorDataProvider`, `CameraFrameProvider`, `NavigationRouteProvider`, and `DiagnosticTransportProvider` interfaces with explicit `ConnectionState` (`DISCONNECTED`, `CONNECTING`, `LIVE`, `STALE`, `DEGRADED`, `SIMULATED`, `ERROR`).
- **Rationale**: Hardware (XIAO ESP32-S3 Sense + VL53L5CX + LSM6DS0) is under parallel development. Simulation and phone-camera modes allow full pipeline development and testing while preventing simulated values from ever being mistaken for physical sensor telemetry.

## ADR-004: Native Android LocationManager Over Proprietary Play Services
- **Decision**: Use Android framework `android.location.LocationManager` (`GPS_PROVIDER`, `NETWORK_PROVIDER`, and `FUSED_PROVIDER` on API 31+) instead of Google Play Services Location.
- **Rationale**: Eliminates proprietary GMS dependencies and works reliably across AOSP devices and emulators without Play Services billing/API assumptions.

## ADR-005: OpenStreetMap + OpenRouteService + MapLibre for Pedestrian Navigation
- **Decision**: Use OpenRouteService (`foot-walking` profile) when an ORS API key is configured in `local.properties`, MapLibre for map rendering, and an explicitly labeled `DemoNavigationProvider` fallback when no key or network is present.
- **Rationale**: Avoids mandatory Google Maps billing, honors OSM/Nominatim usage policies, and ensures the app builds and demonstrates navigation flows without secrets committed to VCS.

## ADR-006: Binary BLE Protocol + Wi-Fi MJPEG/JPEG Camera Stream
- **Decision**: Use compact little-endian binary BLE packets with sequence numbers and monotonic timestamps for VL53L5CX (64 zones) and LSM6DS0 (6-axis) at ~10 Hz, plus separate BLE characteristics for diagnostic logs and allowlisted commands; use HTTP JPEG/MJPEG over Wi-Fi bound via `ConnectivityManager.bindProcessToNetwork` / socket factory when needed so cellular/internet navigation remains reachable.
- **Rationale**: JSON at 10 Hz over BLE exceeds throughput/MTU comfortably; binary framing with CRC8/sequence numbers supports loss detection and fragmentation cleanly.

## ADR-007: Local AI (LiteRT + YOLOv8n) & Deterministic Voice Intent Parser
- **Decision**: Use Google LiteRT (`com.google.ai.edge.litert`) for local YOLOv8n inference and deterministic keyword/pattern intent parsing for voice commands.
- **Rationale**: Enforces the strict no-cloud-AI requirement and guarantees offline obstacle detection and predictable voice control.

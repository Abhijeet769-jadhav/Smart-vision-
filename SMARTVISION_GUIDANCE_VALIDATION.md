# SmartVision — Calm Walking Guide Implementation & Validation Report

**Git Baseline:** `f57937ea700f0696dde1d1966e252c6b266c0e1d` (branch `master`)  
**Working Tree:** Dirty / uncommitted (**NOT committed**, as instructed)  
**Pre-Run Debug APK SHA-256:** `BC56B31650E709A73DBE7988142C1B2EA4D1648967D23F1FEFAD3B9033EBEE40` (`105,831,983` bytes)  
**New Debug APK:** `C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\app\build\outputs\apk\debug\app-debug.apk`  
- Size: **`106,013,163` bytes (`101.10 MB`)**  
- SHA-256: **`6547B2AF78C16AF699A0DDEBD39EAE69319929359CF6644D7136A36EA19327AD`**  
- Built: `12/20/2026 14:51:03`  
**New Release APK (R8, unsigned):** `C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\app\build\outputs\apk\release\app-release-unsigned.apk`  
- Size: **`24,899,258` bytes (`23.75 MB`)**  
- SHA-256: **`B7CEF23208FE53CCD4954C31A28AAD08829C91CD15BDA4AB6B8B93CDFC716E77`**  
- Built: `12/20/2026 14:58:46`

---

## 1. Status Matrix (Active / Experimental / Deferred / Blocked)

| Area | Status | Notes |
|---|---|---|
| Calm event-based speech (`HazardStateMachine`) | **Active — Automated Pass** | Suppresses stationary side `AWARENESS` and persisting unchanged noncritical repeats indefinitely (even across wording/track-ID churn). Bounded persistent `CRITICAL` re-warn (`3 s`). |
| Grade-all-regions-first ranking (`ObstacleAnalyzer`) | **Active — Automated Pass** | Static `CRITICAL` hazard can no longer be hidden by a faster lower-grade `WARNING`. Suppressed candidates logged. |
| Side-claim suppression on rapid head turn | **Active — Automated Pass** | Uses `"nearby"` without asserting `left`/`right` when `|gyroZ| > 120 °/s`. |
| ST UM2884 ToF validity semantics (`SensorModels` / `WifiSensorProvider`) | **Active — Automated Pass** | Raw status `1` rejected; `5` valid; `6`/`9` low confidence; legacy packets without status keep `VALIDITY_UNKNOWN (-1)` (never invent `5`). |
| Duplicate acquisition & reboot guard (`WifiSensorProvider` / `TofProcessor`) | **Active — Automated Pass** | Duplicates never integrate into EMA/speed/TTC/miss counts; reboot/gaps reset speed/IMU; `expireIfStale()` expires stopped streams. |
| `ImuFilter` axis remap, stability bias, `MotionState` | **Active — Automated Pass** | No hardcoded `-90°` roll subtraction; yaw drift explicitly uncertain. |
| `ByteTracker` `dt`-aware prediction | **Active — Automated Pass** | Velocity in normalized units/sec; predicted-only boxes never emitted. |
| Session generation & validity-on-dequeue (`GuidanceEngine` / `AudioPriorityManager`) | **Active — Automated Pass** | Authoritative `SessionState`, generation check blocks ghost speech after Stop, routine speech purged behind `CRITICAL`. |
| Live host default (`192.168.4.21`) | **Active — Code Updated** | Supersedes `192.168.55.21` while remaining configurable; verified live earlier on MAC `ac-27-6e-a7-a5-88`. |
| Calibrated 2D projection fusion | **Experimental (Shadow Only, Default OFF)** | Reversible `Shadow 2D Fusion` chip in `Test` tab; checks X+Y overlap without `CENTRE` FOV bypass and abstains on ambiguous overlap. |
| Engineering diagnostics & decision trace (`Test` tab + export) | **Active — Build Verified** | Displays & exports trace buffer, raw ToF/validity, network/latency/freshness, inference/TTS timing, explicit `UNKNOWN` HW capture time. |
| Opt-in local JSONL recorder & replay (`SessionRecorderReplay.kt`) | **Active — Unit Tested** | Bounded `20 MB` / `2000` records, zero mic/media by default, delete button in `Test` tab. |
| OV3660 fine-tuning (`scripts/FINETUNE_OV3660_WORKFLOW.md`) | **Deferred (Pending Dataset)** | Baseline `yolo26n_{320,416,640}_int8.tflite` preserved intact. |
| Physical Vivo phone / ESP32-S3 / earbuds / Maps validation | **Blocked (No ADB Device)** | `adb devices -l` empty; `:app:connectedDebugAndroidTest` and physical bench runs A–I not executed. |

---

## 2. Automated Verification Results
- **Command:** `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --no-daemon --offline`
- **Result:** **BUILD SUCCESSFUL** in `3m 31s`
- **JVM Unit Tests (`:app:testDebugUnitTest`):** **40/40 passed (`0` failed, `0` errors, `0` skipped)**
  - `AiAndFusionTest`: `8/8`
  - `AudioPriorityTest`: `2/2`
  - `TofAndImuTest`: `6/6`
  - `WifiSensorProviderTest`: `4/4`
  - `CalmWalkingGuidanceRegressionTest`: `12/12` (covers all 12 Section 9 deterministic scenarios)
  - `NavigationAndHardwareLabTest`: `7/7`
  - `UiAccessibilityTest`: `1/1`
- **Instrumentation (`:app:connectedDebugAndroidTest`):** **BLOCKED** (no attached ADB device/emulator).

---

## 3. Changed-File Summary (Uncommitted on `f57937e`)
- **New files:**
  - `app/src/main/java/com/smartvision/app/guidance/HazardStateMachine.kt`
  - `app/src/main/java/com/smartvision/app/hardwarelab/DecisionTrace.kt`
  - `app/src/main/java/com/smartvision/app/hardwarelab/SessionRecorderReplay.kt`
  - `app/src/test/java/com/smartvision/app/guidance/CalmWalkingGuidanceRegressionTest.kt`
  - `scripts/FINETUNE_OV3660_WORKFLOW.md`
  - `SMARTVISION_GUIDANCE_VALIDATION.md`
- **Modified core files:** `AppConfig.kt`, `SensorModels.kt`, `PerceptionModels.kt`, `AudioGuidanceModels.kt`, `WifiSensorProvider.kt`, `TofProcessor.kt`, `ImuFilter.kt`, `ByteTracker.kt`, `ImagePreprocessor.kt`, `ObstacleAnalyzer.kt`, `SensorFusionEngine.kt`, `AudioPriorityManager.kt`, `AlertManager.kt`, `GuidanceEngine.kt`, `HardwareConnectionManager.kt`, `EngineeringDiagnostics.kt`, `HardwareTestManager.kt`, `SelfTestRunner.kt`, `DiagnosticReportExporter.kt`, `SmartVisionViewModel.kt`, `HardwareLabScreen.kt`, `AGENTS.md`, `context/12`, `context/13`, `context/14`.
- **Modified tests:** `AiAndFusionTest.kt`, `WifiSensorProviderTest.kt`, `NavigationAndHardwareLabTest.kt`, `SmartVisionEndToEndTest.kt`.

### Rollback Steps
To discard only the uncommitted working-tree changes while preserving `f57937e` and untracked `context/` files:
```powershell
cd SmartVision
git checkout -- app/src AGENTS.md
# Optionally remove newly created files:
# Remove-Item app\src\main\java\com\smartvision\app\guidance\HazardStateMachine.kt, app\src\main\java\com\smartvision\app\hardwarelab\DecisionTrace.kt, app\src\main\java\com\smartvision\app\hardwarelab\SessionRecorderReplay.kt, app\src\test\java\com\smartvision\app\guidance\CalmWalkingGuidanceRegressionTest.kt, scripts\FINETUNE_OV3660_WORKFLOW.md
```

---

## 4. Physical Validation Results (Pending — Do Not Mark Passed)

| Check | Status | Notes / Result |
|---|---|---|
| 10 min sensors only + 10 min with MJPEG at 0.5/1/2/3/5 m | **NOT TESTED** | Close browser dashboard; record which stream drops first. |
| Soft targets at 0.5 / 1.2 / 2.5 m (10× per side + vertical + pole/overlap) | **NOT TESTED** | Record in `context/validation/trials.csv`. |
| Quiet-chair 2 min + 20 timed transitions (p50/p95/max audible latency) | **NOT TESTED** | Engineering goal: p95 <= 500 ms (unmeasured). |
| Notification Stop + 10 Maps launches + 30/60 min endurance (4 GB phone) | **NOT TESTED** | Track PSS, thermal, battery, audio overlap. |

## 5. Smallest Remaining Physical Experiment Per Blocked Decision
1. **Firmware schema & `LSM6DSO` vs `LSM6DS0` + units:** Inspect flashed `.ino` + verify `ay ≈ -1.01 g` physical mount orientation on the glasses.
2. **ESP32 `:81/stream` timeout:** Close any browser tab holding `:81/stream`, connect phone directly on `192.168.4.21`, and check `Test` tab FPS & `camera_frame_age_ms`.
3. **Direction flips (`flipHorizontal`/`flipVertical`):** Hold a soft target at `1.0 m` on wearer's **LEFT**, **CENTRE**, **RIGHT**; compare raw `0..63` indices vs oriented heatmap in `Test` tab.
4. **Thin-pole `robustRegionMin` tuning:** Record raw vs filtered ToF on a broomstick at `0.8 m` vs `2.5 m` wall using `Record` button.

## 6. Recommended Next Stage
Install the new `app-debug.apk` (`SHA256: 6547B2AF...`) on the Vivo phone, run **Bench Checks 1–2** first (stationary 10 min + measured `0.5/1.2/2.5 m` L/C/R targets with `Export JSON` and `trials.csv`), and **do not** enable calibrated 2D fusion as the live path or widen to unsupervised walking until those physical gates pass. SmartVision remains an experimental supplemental aid, never an independently deployable or error-free product.

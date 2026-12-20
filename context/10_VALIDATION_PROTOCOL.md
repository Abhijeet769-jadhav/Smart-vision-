# Bench first
Use a fixed mount, measured marks, soft targets and a sighted observer. Keep the wearer stationary until erroneous directions, delay, stale warnings and Stop failures have been addressed. Never rely on this prototype for unaided walking.

| Run | Procedure | Evidence / failure |
|---|---|---|
| A | 10 cold starts, denied permissions and no glasses | Exit reason, PID and logcat if closure returns |
| B | 10 min at 0.5 m hotspot separation, sensors only then combined stream | Poll timing, frame age, acquisition freshness, stalls |
| C | Repeat 60 s each at 1, 2, 3 and 5 m, then return close | Note which stream fails first, HTTP errors and recovery |
| D | Wall at 0.5, 1.2 and 2.5 m, then target left/centre/right ten trials each | Signed error, absolute error, invalid rate, direction confusion |
| E | Quiet scene 2 min, fixed obstacle, remove it, reintroduce closer | Count false repeats, stale speech, missed escalation |
| F | Pole at 0.8 m, person at 2 m, separately and together | Wrong object attribution or missed depth hazard fails |
| G | 20 timed target transitions, 5 disconnects and notification Stop cycles | Actual audible latency, missing events, automatic recovery, no residual session speech |
| H | 10 Maps launches and 30 min combined, screen locked and unlocked | Verify ongoing new sensor decisions and audible alerts |
| I | 60 min endurance after earlier checks pass | Crashes, ANRs, memory trend, thermal throttling and battery |

Stop progression for any missed critical bench hazard, wrong-side critical alert, stale confident distance or failed shutdown. Retest fixes on held-out trials. Passing finite trials does not guarantee field safety.

## Reproduction
On Windows run gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease and, with a test device, gradlew.bat :app:connectedDebugAndroidTest. Record failures separately. Use adb devices -l and adb logcat -b all -v threadtime before reproduction. Redact exports.

Use the CSV template per event. Future debug recorder should pair JPEG references with JSONL sample IDs, clock domains, raw zones, validity, IMU, decisions, alerts and independent ground truth. Bound storage, require opt-in and isolate replay from live assistance. Split by session before tuning.

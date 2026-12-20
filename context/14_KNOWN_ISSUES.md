# Risk register
Use the latest agent numbering for SV-13. Earlier conversational IDs conflicted. Use descriptive names for unconfirmed aliases and reconcile with the current repository before assigning new IDs.

| ID | Evidence and next check |
|---|---|
| SV-01 | Audit found notification Stop only stopped service. Verify session teardown during inference and speech. |
| SV-02 | Audit found previous distance retained on invalid region. Invalidate range and reset speed/TTC, then test recovery. |
| SV-03 | 25 identical replies can trigger stale. Separate HTTP health from new physical acquisitions. |
| SV-04 | SOI timestamp change reported. Check delayed decode regression and capture uncertainty. |
| SV-05 | Regional association ignores vertical overlap. Test close pole and distant person. |
| SV-06 | Single-zone outlier removal risks missed poles. Compare raw and filtered depth. |
| SV-07 | First Wi-Fi network choice may misroute. Verify hotspot host, ESP reachability and mobile internet together. |
| SV-08 | Frame-step velocity under jitter. Measure ID switches. |
| SV-09 | IMU scaling inferred from magnitude. Confirm firmware units. |
| SV-10 | Calibration functions lack UI. Verify bias and mount orientation before enabling. |
| SV-11 | Recorder interfaces reported. Full replay and scoring pending. |
| SV-12 | Manifest whitespace corrected per agent. Rebuild to verify. |
| SV-13 | Concise speech omits metres. | **automated pass** (`f57937e`, verified again in 40/40 JVM tests; check on earbuds) |
| SV-15 | `WARNING` with lower effective distance could hide static `CRITICAL` region. | **automated pass** (`ObstacleAnalyzer` now grades all 3 regions first; `scenario8`) |
| SV-16 | ST raw status `1` accepted as valid; legacy packets invented status `5`. | **automated pass** (`SensorModels`/`WifiSensorProvider` reject raw `1`, use `VALIDITY_UNKNOWN=-1`) |
| SV-24 | `ObstacleAnalyzer.evaluateCalibratedShadow()` called mutating `RectF.intersect()` instead of non-mutating `RectF.intersects()`, shrinking overlapping boxes in place and dropping `base_640_proxy` F1 from `0.5941` → `0.4105` (-18.4 pp). | **automated pass** (fixed to `RectF.intersects()`, `scenario13`, verified identical F1/mAP@0.5 across `VIDEO_ONLY` and `EXTERNAL_PROXY_DEPTH` in Phase 2 replay) |
| SV-25 | `AudioPriorityManager.clearAll()` did not clear `lastSpokenByKey` / `lastMessageByKey`, so restarting a session (`HazardStateMachine.reset()` resets IDs to `hz_1`) could suppress a brand-new `CRITICAL` Stop alert (`vBzRkuHzUpRt-EhtMjPQODCEflzDjqio f=00`). | **automated pass** (fixed in `AudioPriorityManager.clearAll()`, `scenario14`, verified `critical_episodes_alerted` increased `1/4 → 2/4` in Phase 2 replay) |

## Physical symptoms reported by user
SV-17 repetitive speech, SV-18 wrong side, SV-19 irrelevant Stop, SV-20 perceived 2–3 s lag, SV-21 fusion mismatch, SV-22 navigation failure and SV-23 intermittent freezes. These reports do not identify root causes. For navigation first distinguish launch, route start, internet, background processing and audio overlap.

For each issue add reproduction, raw evidence, failing test, patch revision, rerun and device result. Use open, suspected, changed, automated pass, device verified or blocked. Never close a physical issue solely from a JVM pass.

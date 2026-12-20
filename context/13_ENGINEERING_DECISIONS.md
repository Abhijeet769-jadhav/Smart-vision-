# Decision history
| Decision | Reason | Revisit when |
|---|---|---|
| Wi-Fi carries all glasses data | Latest physical configuration supersedes BLE plans | Firmware contract changes |
| Local Android perception | No cloud AI dependency | Product owner changes scope |
| Retain YOLO26n variants | Existing baseline available | Same-session accuracy and timing favor another option |
| Short event-driven speech with reliable metres | User reported constant talking and incorrect guidance | Controlled listening tests |
| External Maps plus independent assistance | Avoid paid routing and preserve hazard alerts | Device tests expose limitations |
| Test tab for engineering controls | Keep normal interface simple | User needs change |
| Defer geometry and gain changes | Missing calibration and repeatable evidence | Matched physical recordings available |
| Event-based `HazardStateMachine` (`2026-12-20`) | Replaces periodic 6s/8s noncritical speech loops with calm lifecycle tracking while keeping bounded `CRITICAL` re-warnings | Physical listening trials |
| Shadow-only 2D projection fusion (`2026-12-20`) | Compare behind reversible switch without altering live baseline audio until physical rig calibration passes | Bench calibration dataset verified |
| Update default ESP32 host to `192.168.4.21` (`2026-12-20`) | Matched live hotspot discovery on MAC `ac-27-6e-a7-a5-88` (still configurable) | Hotspot subnet changes |

For each new decision record date, revision, problem, options, chosen change, supporting run IDs, tradeoffs, regression test and rollback. Separate approval from implementation and implementation from device verification.

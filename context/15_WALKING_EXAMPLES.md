# SmartVision walking examples

See `01_PRODUCT_REQUIREMENTS.md` for full scenario details.

| Situation | Expected behavior | Example voice output |
|---|---|---|
| Start destination | Confirm, start assistance, hand off to Maps walking mode | “Starting obstacle assistance. Opening walking directions to the library.” |
| Clear of relevant hazards | Remain quiet | *(no speech; this does not mean the path is clear)* |
| Valid, associated obstacle ahead | Concise alert with reliable range | “Obstacle ahead, 1.2 metres.” |
| Calibrated left hazard | State side only after physical mapping tests | “Obstacle on your left, 0.8 metres.” |
| Independently confirmed urgent ToF hazard | Immediate warning without waiting for YOLO | “Stop. Obstacle ahead.” |
| Same unchanged, noncritical obstacle | Suppress repeat until meaningful change | *(no repeated speech)* |
| Ambiguous object-depth association | Do not assign that object's distance | “Obstacle ahead.” only if depth warning itself is valid |
| Stale or lost sensor data | Indicate degraded assistance; never announce stale distance | “Obstacle assistance is unavailable.” |
| User stops assistance | End session and clear queued speech | *(no further session alerts)* |

All values and directions in these examples are illustrative. Test expected outputs against recorded/ground-truth scenarios and the actual phone, firmware and earbuds.

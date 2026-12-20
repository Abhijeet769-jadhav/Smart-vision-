# SmartVision validation starter

Extract this folder beside the existing AGENTS.md in the SmartVision repository. If Windows creates a second enclosing folder, point your agent to the inner folder that contains this file. Keep your existing AGENTS.md and context/ intact.

Paste this into your coding agent.

> Read AGENTS.md and SmartVision_Validation_Start/SmartVision_Validation_Master_Prompt.md. Execute the validation assignment in the actual Android checkout. Use the starter files as inputs. First run the stationary speech and new-danger regressions, then attempt the three-session SANPO smoke test. Continue with independent work if access or labels are missing. Keep all experiments offline, preserve production defaults and leave the sealed evaluation unopened. Report what ran, the first failure and the exact command I should run next.

## Contents

| File | Use |
|---|---|
| SmartVision_Validation_Master_Prompt.md | Full assignment including sources, replay, scoring, bounded tuning and physical checks. |
| datasets.json | Ten source records, including a separate synthetic entry and two reference-only records. Verify terms before import. |
| recording_plan.csv | Fifty empty planning slots. Role suggestions express target counts. Always respect official splits and group independence first. Do not fill the sealed rows with labels or private details. Use opaque links to a separate evaluator. |
| event_labels.csv | Blank header for independent human review. One row per event or reviewed quiet interval. Times are milliseconds in session time. Use blank for unavailable numeric fields, UNKNOWN for unknown categories and a pipe between multiple allowed or forbidden claims. |
| event_example.json | One made-up event with separate prediction and evaluator-only matching data. |
| scoring_cases.json | Ten synthetic scoring checks including silence, late alerts, wrong sides, duplicate speech, invented distance and urgency during suppression. |

## First run

The agent should create the tools under validation/ in your checkout. Begin with the fixture tests, then import three approved development recordings before scaling. The starter contains no videos, model weights, trained app, live sensor data or measured performance. Do not use these examples as training data or certification. Never replace your normal mobility aid with a development build.

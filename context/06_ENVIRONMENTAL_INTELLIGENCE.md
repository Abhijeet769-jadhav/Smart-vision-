# Decide what matters
Glasses face direction can differ from walking direction. The centre band is a provisional proxy. During a head turn, reduce certainty of naming a hazard while keeping independently supported proximity warnings available.

| Scene | Desired decision |
|---|---|
| Stationary chair beside the path | Suppress routine repeats unless risk changes |
| Nearby obstacle with no YOLO label | Warn from trustworthy depth alone |
| Person behind nearer undetected object | Avoid assigning the near range to the person |
| Two objects in one region | Abstain from ambiguous named ranges |
| Side object entering the path | Reassess motion, direction and closing risk |
| No fresh depth | Mark assistance degraded, omit numeric range |

Evaluate thin objects separately. Compare raw nearest cell, next cell, quality and persistence before discarding an outlier. Test both one-frame noise and a real narrow target. Keep unsupported hazards such as stairs, curbs and glass in the limitations log. Do not issue steering commands from sparse free-space evidence.

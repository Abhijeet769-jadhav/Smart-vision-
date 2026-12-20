# Depth association
Baseline groups columns 0–2, 3–4 and 5–7. Regional minima are filtered with adaptive EMA. A tracked box may inherit the region minimum when alone in its direction, area ≥2.5%, within horizontal coverage or centre, depth available and fresh, receipt gap ≤350 ms and no detected turn above 120°/s. Inspect missing IMU behavior. Current 62° camera and 45° depth assumptions require measurement. Vertical offset was unused.

## Calibration sequence
1. Fix the glasses on a bench. Define left from the wearer's viewpoint. Move a broad target horizontally and vertically. Save camera boxes and raw zone indices. Check flips, crop and axis order independently.
2. At several measured distances collect target corner observations. Estimate camera intrinsics, distortion and rigid camera-to-depth transform. Validate on different positions. Avoid using FOV ratios alone as calibration.
3. Candidate mapping projects valid depth zone footprints into camera pixels with uncertainty. Compare overlapping depth clusters against each box. Abstain for occlusion, ambiguous ownership, stale input or boxes outside coverage. Retain independent depth warnings.
4. Compare baseline and candidate on identical sessions. Report correct named associations, wrong named associations, abstentions and distance error separately. Test an unseen close pole before a detected person.

Android elapsed time aligns receipts. SOI is first JPEG bytes observed by the parser. Capture time remains unknown without source metadata and clock mapping. Match only comparable times. Use IMU for motion compensation only after validating timing and mount axes.

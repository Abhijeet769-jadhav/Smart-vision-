# SmartVision AutoTune

**One local run, no annotation dashboard.** The workflow reads your existing frozen DayPilot queue, keeps your saved boxes, adds machine-generated proposals and fits a separate experimental YOLO26n checkpoint. It does not edit the original reviews or the phone app.

## Run on your Windows PC

1. Extract the ZIP into C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\. You should see SmartVision_AutoTune and SmartVision_DayPilot side by side. Keep the original DayPilot folder where it is.
2. Close the review desk so the source files stay consistent. Double-click **SmartVision_AutoTune\RUN_AUTO.bat** once. No need to click Suggest or run the old training script. If you prefer your coding agent to run it, give it AGENT.md in this folder.
3. The terminal first prints the actual queue and saved reviews. The first run needs Python 3.12, internet for Python packages and model weights, and several GB of disk space. Model inference and training run locally. The script includes no step to upload your footage. Keep the terminal open.
4. Open **SmartVision_AutoTune\local\latest_run.json** to find the run directory. A successful full run prints the path to **RESULTS.md**. Start with that file. When memory is tight, close the failed terminal and use **LOW_MEMORY.bat** instead.

The old “146 skipped existing” message counted existing suggestion records. It gives no count of finished reviews or accepted boxes. AutoTune uses the saved reviews and runs its own detectors, independently of that suggestion cache.

## What gets labeled

| Target | Class ID | Meaning |
|---|---:|---|
| Table | 60 | Existing dining table category expanded to include tables and desks |
| Stairs | 80 | Visible staircase as a single region |
| Door | 81 | Door region, with no open, closed or passable state |
| Pole | 82 | Upright pole as an additional walking hazard |

The remaining original COCO IDs stay in their original positions. Stair boxes do not tell you about up versus down, the first step or a drop-off. A table box gives no reliable edge distance. A predicted door does not justify telling a person that an opening is clear.

## Processing and speed

- Only eligible training and validation images are scanned. The queue size and exclusions come from your actual manifest. Dark and sealed test frames are left alone. A group crossing splits or an identical file in train and validation stops the run.
- A pretrained YOLO26s model suggests common classes. Grounding DINO Tiny searches for the four focus classes. Both see the original image and a mirrored copy. A proposal needs a same-class match with at least 0.5 overlap (IoU) after reversing the flip. Score filters and conflict checks reduce proposals. Consistent mistakes can still pass.
- Saved boxes take priority. In partially labeled positive training images, only strong, well-separated original-category additions can fill gaps. Saved empty reviews suppress original-category additions, including class 60. New stairs, doors and poles can still be added. Unusable, duplicate and unresolved empty frames stay out of training. Predictions remain AI labels, never human approvals.
- The default CPU plan runs the two detectors in separate processes when at least 5.5 GiB RAM is available and at least three CPU threads are permitted. It shares up to six threads. Low-memory systems run one detector at a time. A CUDA-enabled PyTorch installation can use one GPU sequentially. Only one training run is launched. The 416-pixel training size, 12-epoch cap, frozen early layers, batch of four and early stopping are pilot settings. Actual speed depends on hardware.
- An internal group holdout from the training split monitors checkpoints. DayPilot validation only enters the comparison after training. The sealed test set and night clips remain untouched.
- Re-running reuses completed detector caches keyed by image file hash and pipeline version. Each launch creates a new run. Interrupted training starts a fresh fit. Model weights are downloaded during the first full run, and are not in the ZIP.

## What the output means

| File under local\runs\<run> | How to use it |
|---|---|
| audit.json | Read the split counts, saved review file count and exclusions. |
| labels.json | Inspect frame decisions and the source of each box if needed. |
| counts.json | Check coverage by class, source and training group before the monitoring split. |
| fit.json | Check actual fit inputs after splitting. A zero means no usable example in the fit. |
| candidate\weights\best.pt | Experimental checkpoint, only created if training succeeds. |
| RESULTS.md and comparison.json | Compare matched boxes on existing references separately from agreement with AI suggestions. |
| baseline_unmatched.json and candidate_unmatched.json | See unmatched reference boxes for each model. |

A match uses the same class and IoU of at least 0.50. Incomplete references cannot establish accuracy or the false-positive rate. The new categories lack independent human verification. Low support, repeated views and the expanded output head can degrade results on older classes. The training program's charts describe the internal monitoring subset.

**Keep the candidate separate from the app.** Its 83 labels require a compatible decoder. This experiment cannot validate glasses-camera performance, range, sensor fusion, warning latency or walking safety.

## Troubleshooting without relabeling

If the local fork has different field names, consult AGENT.md. A failure is recorded in local\last_error.txt when auto.py handles it. Dependency setup errors appear in the terminal. A failed run may lack a report. The included selftest.py uses temporary synthetic images to exercise data handling and multiprocessing. It does not load the real models.

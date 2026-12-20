# SmartVision · First daylight training run

Keep your 58 original clips in the videos folder. Extract this ZIP into the folder below.

    C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\

The file 01_OPEN.bat should be inside SmartVision\SmartVision_DayPilot\. Its sibling folder is SmartVision\videos\. Move the kit up one level if Windows adds another enclosing folder. The program locates the videos relative to its own directory.

## First run

Use Windows with Python 3.12, the Python launcher or a working python command. First use may download FFmpeg, training libraries and official YOLO26n weights. Training packages can occupy several GB. This standalone pilot uses its own .venv and local folders. It does not require an Android phone connection or a running dashboard.

1. **Double-click 01_OPEN.bat**. Keep the command window open. It scans the videos recursively, decodes local files and opens a private local review page. If your browser stays closed, copy the full local URL printed in the window. Check the usable, duplicate and error counts. See local/pilot.json for source paths, available stream details, sampled times in seconds, hashes and skipped files.
2. **Group the clips before confirming.** All scenes start as Outdoor day. Set the indoor clips to Indoor and the two dark ones to Dark. Give clips from the same route, room, repeated take or continuous walk the same group name, such as courtyard1. Exact duplicates are skipped automatically. Use the preview to catch near duplicates yourself. The entire group containing a dark clip is set aside. For a clip with mixed light, inspect the original before tagging. Groups matter more than exact counts.
3. **Save & preview split**. Review which clips are assigned to training, validation, reserved test and dark. Confirm groups once satisfied. The approximate 60/20/20 allocation applies to the remaining groups, with an indoor balancing preference. For 56 independent usable clips this targets 34/11/11. The selected counts can differ. Reserved test and dark clips are excluded from training, suggestions and the review queue. Only the split is reserved. Enforcement is local software, not encryption.
4. **Double-click 02_SUGGEST.bat** if you want automatically proposed training boxes. Let it finish and refresh the review page before editing. Saved labels persist. Suggestions use the COCO detector and can be incomplete. If the package or weights cannot download, you can still label frames by hand. Validation frames always start without predictions.
5. **Review the frames.** Select the correct class and drag a rectangle around each visible item from the list. To change a box select its numbered button, then choose the correct class or delete it and redraw. Use New box before drawing another class. Include objects that the suggestions missed. Use Save review & next. Save a blank frame only if you checked that it contains no object in the list. Exclude unusable frames sparingly and explain exclusions in Notes. Include real empty scenes and difficult clear examples. Reopen 01_OPEN.bat to resume if the server stops.
6. **Double-click 03_TRAIN.bat** after all training and validation samples are resolved. This step requires reviewed positive boxes in both splits. It evaluates the original trainable YOLO26n checkpoint, fine-tunes a separate candidate and evaluates the best checkpoint on the same validation set. The initial experiment uses 416 pixel model input, 20 epochs maximum, patience 5, batch 4 and the first 10 layers frozen. These are starting settings. Training may take a long time on CPU. The script uses a CUDA device when available to PyTorch. To reduce memory use, open Command Prompt in the kit folder and run the following.

       start.cmd train --batch 1 --epochs 10 --size 416

## What the kit produces

Each attempt has its own local\runs\<run_id>\ directory. The comparison is on development validation data. The final test clips remain reserved.

| File | Meaning |
|---|---|
| counts.json | Number of reviewed images and labeled boxes per class and split, plus exclusions |
| environment.json | Software versions and original checkpoint hash |
| baseline.json and candidate.json | Validation metrics for both detectors |
| comparison.json | Both sets of results and the exact path to best.pt |
| day_candidate\weights\best.pt | Experimental checkpoint if training completed |
| dataset\day.yaml | Detector training dataset specification |

For a preparation check without training, after review run this in the kit directory.

    .venv\Scripts\python.exe pilot.py train --prepare-only

## Scope and next steps

- Input dimensions and filenames may vary. The importer uses FFmpeg's normal orientation handling and samples one frame near the beginning and then about every three seconds, using the video timeline. Review copies are aspect-preserving JPEGs up to 1280 pixels on the long side. A short event between samples may be missed. Full clips remain available to the Android project's temporal replay tool. Stereo or camera distance is not encoded in these phone recordings.
- Use the original 80 COCO detection categories for this first comparison. Poles, doorways and many hazards are outside that list. Use the notes field to flag these for a separate class expansion study. Notes do not train new classes. If a class has no reviewed examples, its performance is unknown. Check for lost recall on other classes after tuning.
- Compare the new checkpoint with the app's exact LiteRT models through the existing validation code before considering an app update. The included experiment compares two trainable checkpoints on sampled phone frames. It cannot establish real-time speed, audible warning quality, physical distance, ToF fusion or walking readiness. The kit never installs an APK.
- A confirmed pilot is frozen. To correct a grouping error, retain this pilot for audit and extract a new copy under a different folder name beside videos. Keep related recordings together across future runs. For night training use a separate versioned cohort with new independent night sessions. Prevent old held-out clips from entering future training.
- Source videos and review data are private. The kit ignores its own local outputs in Git. Verify that your project's root .gitignore includes /videos/ before committing any other work. You only need to share the aggregate counts and comparison to discuss results. Remove personal file paths before sharing.
- Official documentation for the [training API](https://docs.ultralytics.com/modes/train/), [detector](https://docs.ultralytics.com/tasks/detect/) and [dataset format](https://docs.ultralytics.com/datasets/detect/).


# Run SmartVision AutoTune locally

The owner wants automatic completion of the existing DayPilot queue and an isolated YOLO26n experiment. Proceed without asking the owner to draw or review more boxes. Keep the human review state unchanged. Do not send frames or labels to external services.

1. Work from the SmartVision project root. Read the applicable repository instructions and check Git status. Locate SmartVision_DayPilot\local\pilot.json, the frozen groups, review records and frames. Compare the add-on reader against pilot_local.py or pilot.py. If this fork uses a different schema, adapt only SmartVision_AutoTune\auto.py to the observed schema. Preserve explicit exclusions, human corrections and original group membership. Distinguish drafts from saved reviews and from incomplete saves. Never flatten suggestions into human annotations. If the manifest is missing, locate the original frozen local directory before continuing. Never re-import, reshuffle or overwrite it.
2. Use the existing Python environment where practical. The launcher prepares its own environment and reads system packages. Run these commands in PowerShell from the project root.

~~~powershell
$env:SV_BATCH_NO_PAUSE = "1"
Set-Location -LiteralPath ".\SmartVision_AutoTune"
.\RUN_AUTO.bat
~~~

3. Monitor progress to completion. Diagnose and repair dependency, model download, path, local reader or training errors within this add-on. Reuse cached models if present. If memory runs out, retry LOW_MEMORY.bat. Avoid launching simultaneous training jobs. An existing cache of 146 DayPilot suggestions is not evidence that 146 frames were reviewed. Do not repeat the original suggestion command.
4. Verify that the audit accounts for the actual review queue including any exclusions. The earlier estimate was 146 train and 44 validation. Explain any difference. Use the saved manual boxes preferentially. Scan all eligible original images and keep AI-generated additions separately attributed. If data are missing, report the affected files, never invent them. Do not change existing app thresholds, APKs, TFLite files, the 80-class label map or replay code. Leave test and dark sealed.
5. Check the completed run's audit.json, counts.json, fit.json, checkpoint.json, comparison.json and RESULTS.md. Verify that best.pt loads with the recorded 83 labels. Report the actual number of saved and AI-added boxes, omitted and excluded frames, training group coverage, focus-class counts after monitoring holdout and the exact checkpoint path. Report zero-example classes as unsupported. Compare matched saved validation boxes and machine agreement separately. Flag regressions. Do not present a partially labeled evaluation as precision, overall accuracy or validation of new classes.
6. If the run cannot finish, report the exact error, completed steps and one actionable next step. Do not claim an APK update, real-world safety, physical sensor fusion results or a successful fit without evidence. No app integration, deployment, commits or media uploads are requested.

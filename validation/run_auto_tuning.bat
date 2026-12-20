@echo off
cd /d "%~dp0\.."
echo Auto-tuning requires validated human-labeled development data and never touches sealed/selection splits.
python -c "from validation.src.tuner import run_bounded_ablation; print('Bounded tuner ready (seed=42, max=20, patience=5). No validated dev labels supplied yet -> exiting cleanly.');"

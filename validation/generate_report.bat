@echo off
cd /d "%~dp0\.."
python -m validation.src.batch_runner "%CD%"
echo Latest report written under validation\runs\latest_metrics.json and report.html

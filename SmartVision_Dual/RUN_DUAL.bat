@echo off
setlocal
cd /d "%~dp0"
if exist ".venv\Scripts\python.exe" goto install
py -3.12 -m venv .venv
if errorlevel 1 goto fail
:install
".venv\Scripts\python.exe" -m pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
if errorlevel 1 goto fail
".venv\Scripts\python.exe" -m pip install --upgrade ultralytics
if errorlevel 1 goto fail
".venv\Scripts\python.exe" -u run.py
if errorlevel 1 goto fail
if not defined SV_BATCH_NO_PAUSE pause
exit /b 0
:fail
echo See error above. No completed report for this attempt.
if not defined SV_BATCH_NO_PAUSE pause
exit /b 1

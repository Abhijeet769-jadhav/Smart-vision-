@echo off
setlocal
cd /d "%~dp0"
set "PYEXE=%~dp0.venv\Scripts\python.exe"
if exist "%PYEXE%" goto audit
echo Preparing an isolated folder using installed system packages if possible...
py -3.12 -m venv --system-site-packages .venv
if exist "%PYEXE%" goto audit
python -m venv --system-site-packages .venv
if not exist "%PYEXE%" goto fail
:audit
"%PYEXE%" -u auto.py --audit
if errorlevel 1 goto fail
echo Checking dependencies. The first run downloads model files and may require several GB.
"%PYEXE%" -m pip install --disable-pip-version-check --prefer-binary -r requirements.txt
if errorlevel 1 goto fail
"%PYEXE%" -u auto.py %*
if errorlevel 1 goto fail
echo Automatic workflow finished. Look in local\runs for the newest report.
if not defined SV_BATCH_NO_PAUSE pause
exit /b 0
:fail
echo Step failed. See the message above and local\last_error.txt if present.
if not defined SV_BATCH_NO_PAUSE pause
exit /b 1

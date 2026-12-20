@echo off
setlocal
cd /d "%~dp0"
set "PYEXE=%~dp0.venv\Scripts\python.exe"
if exist "%PYEXE%" goto packages
echo Setting up a local Python environment...
py -3.12 -m venv .venv
if exist "%PYEXE%" goto packages
python -m venv .venv
if not exist "%PYEXE%" goto nopython
:packages
"%PYEXE%" -c "import sys; assert sys.version_info >= (3,10)"
if errorlevel 1 goto nopython
if /I "%~1"=="desk" goto decoder
"%PYEXE%" -c "import importlib.util,sys; sys.exit(int(importlib.util.find_spec('ultralytics') is None))" >nul 2>&1
if not errorlevel 1 goto work
echo Installing the training packages in .venv. The initial download may be large.
"%PYEXE%" -m pip install "ultralytics>=8.4.0,<9"
if errorlevel 1 goto fail
goto work
:decoder
where ffmpeg >nul 2>&1
if not errorlevel 1 goto work
"%PYEXE%" -c "import imageio_ffmpeg" >nul 2>&1
if not errorlevel 1 goto work
"%PYEXE%" -m pip install "imageio-ffmpeg>=0.5,<1"
if errorlevel 1 goto fail
:work
"%PYEXE%" -u pilot.py %*
if errorlevel 1 goto fail
echo Finished.
exit /b 0
:nopython
echo Python 3.10 or newer is required. Python 3.12 is recommended.
:fail
echo The step stopped. Check the message above.
exit /b 1

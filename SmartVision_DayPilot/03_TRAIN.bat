@echo off
cd /d "%~dp0"
python pilot_local.py train %*
pause

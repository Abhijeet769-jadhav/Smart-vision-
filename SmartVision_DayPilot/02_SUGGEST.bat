@echo off
cd /d "%~dp0"
python pilot_local.py suggest %*
pause

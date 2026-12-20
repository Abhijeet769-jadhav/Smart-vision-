@echo off
cd /d "%~dp0"
call RUN_AUTO.bat --workers 1 --threads 3 --batch 2 --cpu

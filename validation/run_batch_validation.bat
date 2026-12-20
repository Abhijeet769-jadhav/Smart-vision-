@echo off
cd /d "%~dp0\.."
python -m validation.src.batch_runner "%CD%"

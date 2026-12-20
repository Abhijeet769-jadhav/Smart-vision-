@echo off
setlocal
cd /d "%~dp0.."
echo Running SmartVision Validation Phase 2 (LiteRT YOLO26n + REAL Kotlin pipeline)...
python validation\src\phase2_orchestrator.py %*
if errorlevel 1 exit /b 1
echo Done. Open validation\runs\phase2\PHASE2_REPORT.html or run validation\start_dashboard.bat

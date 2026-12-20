@echo off
cd /d "%~dp0\.."
echo === SmartVision Validation Setup Check ===
python --version || exit /b 1
python -c "import cv2, numpy, pandas; print('Python deps OK: cv2', cv2.__version__, 'numpy', numpy.__version__, 'pandas', pandas.__version__)" || exit /b 1
echo Running validation self-tests...
python -m unittest discover -s validation/tests -v || exit /b 1
echo Setup and deterministic self-tests PASSED. (No bulk downloads performed.)

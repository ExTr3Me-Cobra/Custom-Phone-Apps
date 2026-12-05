@echo off
REM Starts Local AI Studio. The desktop/Start menu shortcut does the same thing.
setlocal
cd /d "%~dp0"
if exist "%~dp0python\python.exe" goto :embedded
where py.exe >nul 2>nul
if not errorlevel 1 goto :launcher
where python.exe >nul 2>nul
if not errorlevel 1 goto :system
echo Python was not found. Run INSTALL.bat again.
pause
goto :eof
:embedded
"%~dp0python\python.exe" "%~dp0app.py"
goto :eof
:launcher
py.exe -3 "%~dp0app.py"
goto :eof
:system
python.exe "%~dp0app.py"

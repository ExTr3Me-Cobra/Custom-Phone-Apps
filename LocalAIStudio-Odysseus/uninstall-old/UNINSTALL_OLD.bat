@echo off
cd /d "%~dp0"
if not exist "%~dp0UNINSTALL_OLD.ps1" (
  echo Please extract the ZIP first, then run UNINSTALL_OLD.bat from the extracted folder.
  pause
  exit /b
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0UNINSTALL_OLD.ps1"
pause

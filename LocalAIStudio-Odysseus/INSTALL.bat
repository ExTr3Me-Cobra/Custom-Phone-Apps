@echo off
cd /d "%~dp0"
if not exist "%~dp0install.ps1" goto :notextracted
if not exist "%~dp0overlay\app.py" goto :notextracted
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0install.ps1"
if errorlevel 1 pause
exit /b

:notextracted
echo.
echo  Please extract the ZIP first:
echo    right-click the downloaded ZIP, choose "Extract All...", then
echo    open the extracted folder and double-click INSTALL.bat there.
echo.
pause

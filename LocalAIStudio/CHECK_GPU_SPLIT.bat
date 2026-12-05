@echo off
setlocal
cd /d "%~dp0"
set "OLLAMA_EXE="
if exist "%LOCALAPPDATA%\Programs\Ollama\ollama.exe" set "OLLAMA_EXE=%LOCALAPPDATA%\Programs\Ollama\ollama.exe"
if not defined OLLAMA_EXE if exist "%ProgramFiles%\Ollama\ollama.exe" set "OLLAMA_EXE=%ProgramFiles%\Ollama\ollama.exe"
if not defined OLLAMA_EXE if exist "%~dp0ollama.path" for /f "usebackq delims=" %%O in ("%~dp0ollama.path") do set "OLLAMA_EXE=%%O"
if not defined OLLAMA_EXE for /f "delims=" %%O in ('where ollama.exe 2^>nul') do if not defined OLLAMA_EXE set "OLLAMA_EXE=%%O"
if not defined OLLAMA_EXE (
  echo Ollama executable was not found. Run INSTALL.bat first.
  pause
  exit /b 1
)
echo.
echo Current Ollama model placement:
echo (Send a chat prompt first if no model is listed.)
echo.
"%OLLAMA_EXE%" ps
echo.
echo The PROCESSOR column reports CPU/GPU placement, e.g. 35%%/65%% CPU/GPU.
echo 100%% CPU means no layers were placed on the GPU; 100%% GPU means all fit in VRAM.
echo.
where nvidia-smi.exe >nul 2>nul
if not errorlevel 1 (
  echo NVIDIA GPU status:
  nvidia-smi.exe --query-gpu=name,memory.total,memory.used,memory.free --format=csv
)
echo.
pause

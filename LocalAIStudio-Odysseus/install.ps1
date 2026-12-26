# Medusa AI Studio 3.65 (built on Odysseus) - Windows installer and updater.
# Safe to run again at any time: it keeps your chats, memory and settings, skips what is
# already installed and resumes interrupted model downloads.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # makes Invoke-WebRequest much faster on PowerShell 5.1
try { [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12 } catch {}

$AppName     = 'Medusa AI Studio'
$InstallDir  = Join-Path $env:LOCALAPPDATA 'LocalAIStudio'
$AppDir      = Join-Path $InstallDir 'app'
$DataDir     = Join-Path $InstallDir 'data'
$LogDir      = Join-Path $InstallDir 'logs'
$VenvDir     = Join-Path $InstallDir 'venv'
$PyDir       = Join-Path $InstallDir 'python'
$TempDir     = Join-Path $env:TEMP 'LocalAIStudio-Setup'
$SourceDir   = Split-Path -Parent $MyInvocation.MyCommand.Path
$Port        = 7420
$PyVersion   = '3.14.10'
# Odysseus by pewdiepie-archdaemon (AGPL-3.0), pinned to one exact commit and checked file by file.
$OdyCommit   = '57c3bcea9fab5a45b3b5a3f6b122cc7fa8471f16'
$OdyTreeHash = 'ae118f1e659343383a17426d5543229b71d8c201a1e27220bfc6437ab4b14ca5'
$OdyFiles    = 3689
$OdyUrl      = "https://codeload.github.com/pewdiepie-archdaemon/odysseus/zip/$OdyCommit"
$Models = @(
    @{ Tag = 'qwen3.6:35b-a3b'; Label = 'Qwen3.6 35B-A3B (chat, PowerShell, documents)'; SizeGB = 24 },
    @{ Tag = 'gemma4:26b-a4b';  Label = 'Gemma 4 26B-A4B (pictures, image editor)';      SizeGB = 18 }
)
# Optional "Unfiltered" chat model: an uncensored (abliterated) community build of the chat model by huihui-ai.
# Tried in order; the app finds whichever one is installed.
$UnfilteredTags   = @('huihui_ai/qwen3.6-abliterated:35b-a3b-q4_K', 'huihui_ai/qwen3.6-abliterated:35b-a3b', 'huihui_ai/qwen3.6-abliterated:35b')
$UnfilteredSizeGB = 22
$OldTrialTag = 'gpt-oss:20b'   # removed if present, see below
$Utf8NoBom = New-Object System.Text.UTF8Encoding $false
# Private web search: SearXNG inside its own small, locked-down Linux system (WSL).
$SearchDistro = 'LocalAIStudio-Search'
$RootfsUrl    = 'https://cloud-images.ubuntu.com/wsl/releases/24.04/20240423/ubuntu-noble-wsl-amd64-wsl.rootfs.tar.gz'
$RootfsSha256 = '8251e27ffff381a4af5f41dcb94d867de3e0d9774a9241908ab34555d99315ea'
$SearchPort   = 8888

function Write-Step([string]$m) { Write-Host "`n==> $m" -ForegroundColor Cyan }
function Fail([string]$m) {
    Write-Host "`nINSTALLATION STOPPED: $m" -ForegroundColor Red
    Write-Host 'Fix the problem above, then double-click INSTALL.bat again. Nothing you already have is lost.' -ForegroundColor Yellow
    Write-Host "Details are saved in $LogDir\install.log"
    try { Stop-Transcript | Out-Null } catch {}
    exit 1   # INSTALL.bat pauses so you can read the message
}
# Run a native program without PowerShell 5.1 turning its stderr output into a terminating error.
function Invoke-Native([scriptblock]$Block) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { & $Block } finally { $ErrorActionPreference = $old }
}
function Refresh-Path {
    $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
}
function Test-Python([string]$Exe) {
    if (-not $Exe) { return $false }
    if (-not (Test-Path -LiteralPath $Exe)) { return $false }
    try {
        Invoke-Native { & $Exe -c 'import sys, venv, sqlite3; raise SystemExit(0 if sys.version_info >= (3, 11, 5) else 1)' 2>$null | Out-Null }
        return ($LASTEXITCODE -eq 0)
    } catch { return $false }
}
function Test-OllamaApi {
    try { Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 3 -UseBasicParsing | Out-Null; return $true } catch { return $false }
}
function Find-Ollama {
    Refresh-Path
    foreach ($c in @((Join-Path $env:LOCALAPPDATA 'Programs\Ollama\ollama.exe'), (Join-Path $env:ProgramFiles 'Ollama\ollama.exe'))) {
        if (Test-Path -LiteralPath $c) { return $c }
    }
    $cmd = Get-Command ollama.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}
function Install-Ollama {
    $setup = Join-Path $TempDir 'OllamaSetup.exe'
    Write-Host 'Downloading the official Ollama installer from ollama.com...'
    Invoke-WebRequest -Uri 'https://ollama.com/download/OllamaSetup.exe' -OutFile $setup -UseBasicParsing
    $sig = Get-AuthenticodeSignature -FilePath $setup
    if ($sig.Status -ne 'Valid') { Fail 'The downloaded Ollama installer did not pass its digital-signature check.' }
    Write-Host ("Signed by: " + $sig.SignerCertificate.Subject)
    Get-Process -Name 'ollama app', 'ollama' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Write-Host 'Installing Ollama (silent)...'
    Start-Process -FilePath $setup -ArgumentList '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART' -Wait
    Start-Sleep -Seconds 3
}
function Start-OllamaService([string]$Exe) {
    if (Test-OllamaApi) { return $true }
    $tray = Join-Path (Split-Path -Parent $Exe) 'ollama app.exe'
    if (Test-Path -LiteralPath $tray) { Start-Process -FilePath $tray | Out-Null }
    else { Start-Process -FilePath $Exe -ArgumentList 'serve' -WindowStyle Hidden | Out-Null }
    for ($i = 0; $i -lt 45; $i++) { Start-Sleep -Seconds 2; if (Test-OllamaApi) { return $true } }
    return $false
}
function Restart-Ollama([string]$Exe) {
    Get-Process -Name 'ollama app', 'ollama' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 3
    return (Start-OllamaService $Exe)
}
function Get-InstalledModels {
    try { return (Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 5 -UseBasicParsing).models | ForEach-Object { $_.name } } catch { return @() }
}
function Get-FreeGB([string]$Path) {
    try { return [math]::Floor((New-Object System.IO.DriveInfo([IO.Path]::GetPathRoot($Path))).AvailableFreeSpace / 1GB) } catch { return 999 }
}

# ---------------------------------------------------------------------------------------
New-Item -ItemType Directory -Force -Path $InstallDir, $TempDir, $DataDir, $LogDir | Out-Null
try { Start-Transcript -Path (Join-Path $LogDir 'install.log') -Append | Out-Null } catch {}

Write-Host '============================================================' -ForegroundColor Green
Write-Host '        MEDUSA AI STUDIO 3.65 (Odysseus) - INSTALLER' -ForegroundColor Green
Write-Host '============================================================' -ForegroundColor Green
Write-Host 'Installs a private AI chat app that runs entirely on this PC.'
Write-Host 'Internet is only needed now, to download Python, Ollama, the app, web search and the two AI models.'
Write-Host 'Your chats, files and memory never leave this PC.'
if ($env:OS -ne 'Windows_NT') { Fail 'This installer is for Windows 10/11.' }

$required = @('install.ps1', 'verify_tree.py', 'START.ps1', 'STOP.ps1', 'README.txt', 'search\setup.sh', 'search\run.sh', 'overlay\app.py', 'overlay\localstudio\__init__.py',
              'overlay\routes\chat_routes.py', 'overlay\routes\chat_helpers.py', 'overlay\static\index.html', 'overlay\static\js\markdown.js', 'overlay\localstudio\static\brand\medusa.ico', 'lab\demi_lab.py', 'lab\live.html')
foreach ($f in $required) {
    if (-not (Test-Path -LiteralPath (Join-Path $SourceDir $f))) { Fail "The package is missing $f. Right-click the ZIP, choose 'Extract All', and run INSTALL.bat from the extracted folder." }
}
# Files from a downloaded ZIP carry the 'downloaded from the internet' mark; clear it on our own files.
Get-ChildItem -LiteralPath $SourceDir -Recurse -File -ErrorAction SilentlyContinue | Unblock-File -ErrorAction SilentlyContinue

Write-Step 'Checking this PC'
$ramGB = 0
try { $ramGB = [math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB); Write-Host "System RAM: $ramGB GB" } catch { Write-Host 'Could not read the amount of RAM; continuing.' -ForegroundColor Yellow }
$smi = Get-Command nvidia-smi.exe -ErrorAction SilentlyContinue
$gpuInfo = $null
if ($smi) { $gpuInfo = Invoke-Native { & $smi.Source --query-gpu=name,memory.total --format=csv,noheader,nounits 2>$null | Select-Object -First 1 } }
if ($gpuInfo) { Write-Host "NVIDIA GPU: $gpuInfo (MiB of VRAM)" }
else { Write-Host 'No NVIDIA GPU detected. The models will still run on the CPU, but slowly.' -ForegroundColor Yellow }
if ($ramGB -gt 0 -and $ramGB -lt 32) { Write-Host 'WARNING: Less than 32 GB RAM. The models may not load; close other apps before chatting.' -ForegroundColor Yellow }

# If the app is running (an update), stop it first so its files can be replaced.
$stopScript = Join-Path $InstallDir 'STOP.ps1'
if (Test-Path -LiteralPath $stopScript) { try { & $stopScript -Quiet -Everything } catch { try { & $stopScript -Quiet } catch {} } }
# The phone keeper may still be running from the version being replaced, whose STOP does not know it.
Get-CimInstance Win32_Process -Filter "Name = 'python.exe' OR Name = 'pythonw.exe'" -ErrorAction SilentlyContinue |
    Where-Object { ([string]$_.CommandLine) -like '*keeper.py*' -and ([string]$_.CommandLine).ToLower().Contains($InstallDir.ToLower()) } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }

# ---------------------------------------------------------------------------------------
Write-Step 'Setting up a private copy of Python'
$pyExe = Join-Path $PyDir 'python.exe'
if (-not (Test-Python $pyExe)) {
    $setup = Join-Path $TempDir "python-$PyVersion-amd64.exe"
    try {
        Write-Host "Downloading Python $PyVersion from python.org (about 27 MB; it does not touch any other Python)..."
        Invoke-WebRequest -Uri "https://www.python.org/ftp/python/$PyVersion/python-$PyVersion-amd64.exe" -OutFile $setup -UseBasicParsing
        $sig = Get-AuthenticodeSignature -FilePath $setup
        if ($sig.Status -ne 'Valid' -or $sig.SignerCertificate.Subject -notlike '*Python Software Foundation*') { throw 'the Python installer is not signed by the Python Software Foundation' }
        $pyArgs = "/quiet InstallAllUsers=0 TargetDir=`"$PyDir`" PrependPath=0 Include_launcher=0 InstallLauncherAllUsers=0 Shortcuts=0 AssociateFiles=0 Include_doc=0 Include_test=0 Include_tcltk=0 Include_dev=0"
        $p = Start-Process -FilePath $setup -ArgumentList $pyArgs -Wait -PassThru
        if ($p.ExitCode -ne 0) { throw "the Python installer exited with code $($p.ExitCode)" }
    } catch { Write-Host "Private Python setup did not work ($_). Looking for an installed Python instead." -ForegroundColor Yellow }
}
$pythonExe = $null
if (Test-Python $pyExe) { $pythonExe = $pyExe }
else {
    Refresh-Path
    $cands = @()
    foreach ($v in '314', '313', '312') {
        $cands += (Join-Path $env:LOCALAPPDATA "Programs\Python\Python$v\python.exe"), (Join-Path $env:ProgramFiles "Python$v\python.exe")
    }
    foreach ($c in $cands) { if (Test-Python $c) { $pythonExe = $c; break } }
    if (-not $pythonExe) {
        $cmd = Get-Command python.exe -ErrorAction SilentlyContinue
        if ($cmd -and $cmd.Source -notlike '*WindowsApps*' -and (Test-Python $cmd.Source)) { $pythonExe = $cmd.Source }
    }
}
if (-not $pythonExe) { Fail 'Python could not be set up. Install Python 3.14 from https://www.python.org/downloads/windows/ and run INSTALL.bat again.' }
Write-Host "Python: $pythonExe" -ForegroundColor Green

# ---------------------------------------------------------------------------------------
Write-Step 'Getting Odysseus (the app this is built on) and checking every file'
# The download is kept on this PC, so an update only downloads it again when the pinned version
# changes. Kept or fresh, every file is still checked against the tested version before use.
$cacheDir = Join-Path $InstallDir 'cache'
New-Item -ItemType Directory -Force -Path $cacheDir | Out-Null
$zip = Join-Path $cacheDir "odysseus-$OdyCommit.zip"
Get-ChildItem -LiteralPath $cacheDir -Filter 'odysseus-*.zip' -ErrorAction SilentlyContinue | Where-Object { $_.FullName -ne $zip } | Remove-Item -Force -ErrorAction SilentlyContinue
$staging = Join-Path $InstallDir '_staging'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$src = $null
foreach ($attempt in 1, 2) {
    if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Recurse -Force }
    $fromCache = Test-Path -LiteralPath $zip
    if ($fromCache) { Write-Host 'Already on this PC from an earlier install: not downloading it again.' -ForegroundColor Green }
    else {
        Write-Host 'Downloading...'
        try { Invoke-WebRequest -Uri $OdyUrl -OutFile $zip -UseBasicParsing }
        catch { Remove-Item -LiteralPath $zip -Force -ErrorAction SilentlyContinue; Fail "Could not download Odysseus from GitHub ($_). Check your internet connection." }
    }
    $good = $false
    try {
        [IO.Compression.ZipFile]::ExtractToDirectory($zip, $staging)
        $top = @(Get-ChildItem -LiteralPath $staging -Directory)
        if ($top.Count -eq 1) {
            Invoke-Native { & $pythonExe -I (Join-Path $SourceDir 'verify_tree.py') $top[0].FullName $OdyTreeHash $OdyFiles }
            $good = ($LASTEXITCODE -eq 0)
        }
    } catch { $good = $false }
    if ($good) { $src = $top[0].FullName; break }
    # A kept copy that fails the check is thrown away and downloaded fresh once.
    Remove-Item -LiteralPath $zip -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue
    if (-not $fromCache) { break }
    Write-Host 'The kept copy did not pass the check. Downloading a fresh one.' -ForegroundColor Yellow
}
if (-not $src) { Fail 'The downloaded Odysseus files do not match the version this installer was built and tested with, so nothing was installed.' }
Write-Host 'All files match the pinned, tested version.' -ForegroundColor Green
if (Test-Path -LiteralPath $AppDir) { Remove-Item -LiteralPath $AppDir -Recurse -Force }
Move-Item -LiteralPath $src -Destination $AppDir
Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue
Write-Host 'Adding the Medusa AI Studio changes (two models, safe internet helper, artifacts, read-only files)...'
Copy-Item -Path (Join-Path $SourceDir 'overlay\*') -Destination $AppDir -Recurse -Force

# Keep the installer, launcher and docs next to the app so START, STOP and repairs work later.
foreach ($f in @('INSTALL.bat', 'install.ps1', 'verify_tree.py', 'START.bat', 'START.ps1', 'STOP.bat', 'STOP.ps1', 'PHONE-ACCESS.bat', 'PHONE-ACCESS.ps1', 'DEMI-LAB.bat', 'DEMI-LAB.ps1', 'DEMI-LAB-SETUP.bat', 'DEMI-LAB-SETUP.ps1', 'window-icon.ps1', 'README.txt', 'LICENSE-Odysseus-AGPL.txt', 'upstream-changes.patch')) {
    $s = Join-Path $SourceDir $f
    $d = Join-Path $InstallDir $f
    if ((Test-Path -LiteralPath $s) -and ((Resolve-Path -LiteralPath $s).Path -ne $d)) { Copy-Item -LiteralPath $s -Destination $d -Force }
}
if ($SourceDir.TrimEnd('\') -ne $InstallDir.TrimEnd('\')) {
    foreach ($sub in 'overlay', 'search', 'lab') {
        $dst = Join-Path $InstallDir $sub
        if (Test-Path -LiteralPath $dst) { Remove-Item -LiteralPath $dst -Recurse -Force }
        Copy-Item -LiteralPath (Join-Path $SourceDir $sub) -Destination $dst -Recurse -Force
    }
}

# ---------------------------------------------------------------------------------------
Write-Step 'Checking the app''s Python packages (first run takes a few minutes)'
$venvPy = Join-Path $VenvDir 'Scripts\python.exe'
$newVenv = $false
if (-not (Test-Python $venvPy)) {
    $newVenv = $true
    if (Test-Path -LiteralPath $VenvDir) { Remove-Item -LiteralPath $VenvDir -Recurse -Force }
    Invoke-Native { & $pythonExe -m venv $VenvDir }
    if (-not (Test-Python $venvPy)) { Fail 'Could not create the Python environment for the app.' }
}
# Skipped when the package lists are the same as at the last successful install.
# markitdown reads documents; OpenCV is for Viper Vision (the photo editor).
$extraPkg = @('markitdown[docx,pptx,xlsx,xls]==0.1.10', 'opencv-python-headless==5.1.0.95')
$pkgStamp = Join-Path $VenvDir '.medusa-packages'
$pkgWant = ''
try {
    $pkgWant = ((Get-FileHash -LiteralPath (Join-Path $AppDir 'requirements-bootstrap.txt') -Algorithm SHA256).Hash + '-' +
                (Get-FileHash -LiteralPath (Join-Path $AppDir 'requirements.txt') -Algorithm SHA256).Hash + '-' + ($extraPkg -join ' '))
} catch { $pkgWant = '' }
$pkgHave = ''
if (-not $newVenv -and (Test-Path -LiteralPath $pkgStamp)) { try { $pkgHave = (Get-Content -LiteralPath $pkgStamp -Raw).Trim() } catch {} }
if ($pkgWant -and $pkgHave -eq $pkgWant) {
    Write-Host 'Already installed and unchanged: skipping.' -ForegroundColor Green
} else {
    Remove-Item -LiteralPath $pkgStamp -Force -ErrorAction SilentlyContinue
    Push-Location $AppDir
    try {
        Invoke-Native { & $venvPy -m pip install --quiet --disable-pip-version-check --require-hashes --only-binary=:all: --no-deps -r requirements-bootstrap.txt }
        if ($LASTEXITCODE -ne 0) { Fail 'Installing the pinned pip/certificate bundle failed. Scroll up for the error.' }
        Invoke-Native { & $venvPy -m pip install --disable-pip-version-check -r requirements.txt $extraPkg }
        if ($LASTEXITCODE -ne 0) { Fail 'Installing the app''s Python packages failed. Scroll up for the pip error.' }
    } finally { Pop-Location }
    if ($pkgWant) { [IO.File]::WriteAllText($pkgStamp, $pkgWant) }
}
# Viper Vision's AI tools run on the graphics card when this is present (kept in its own folder so the
# app's own packages are untouched). Not essential: without it the tools run on the processor.
$vvGpu = Join-Path $InstallDir 'viper-gpu'
if (-not (Test-Path -LiteralPath (Join-Path $vvGpu 'onnxruntime'))) {
    try {
        Invoke-Native { & $venvPy -m pip install --quiet --disable-pip-version-check --only-binary=:all: --no-deps --target $vvGpu 'onnxruntime-directml==1.24.4' }
        if ($LASTEXITCODE -ne 0) { Write-Host 'Viper Vision will use the processor for its AI tools (the graphics-card add-on did not install).' -ForegroundColor Yellow }
    } catch { Write-Host 'Viper Vision will use the processor for its AI tools (the graphics-card add-on did not install).' -ForegroundColor Yellow }
}

# Viper Vision's AI models. They come from the owner's own GitHub repository (never from the models'
# original sites), are checked, and are kept in the data folder, so an update finds them already there.
Write-Step 'Getting Viper Vision''s AI models (about 6.2 GB the first time; updates only fetch what is new)'
$vvUrl = 'https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/medusa-viper-models/'
$vvDir = Join-Path $DataDir 'viper_models'
New-Item -ItemType Directory -Force -Path $vvDir | Out-Null
$vvModels = @(
    @{ File = 'gfpgan_v1.4.onnx'; Size = 340358310; Sha = '45E9E0E4EC9CDF15E8649B6CFC6A18D7253DF5059C87E002A6A0B76DEE782B79'; From = 'gfpgan_v1.4.onnx' },
    @{ File = 'codeformer.onnx'; Size = 376951650; Sha = '21710E7AB61C82683576C428E9C1B6FE1ED419586B7B39E394C3449C294B550F'; From = 'codeformer.onnx' },
    @{ File = 'scunet_color-GAN.onnx'; Size = 91264256; Sha = '79AE6073C91C2D25D1F199137A67C8D0F0807DF27219CDD7D890F3CC6D5B43E7'; From = 'onnx__enhance__scunet__scunet_color-GAN.onnx' },
    @{ File = 'scunet_color-PSNR.onnx'; Size = 91264256; Sha = 'B0F8C12F1575BB49E39A85924152F1C6D4B527A4AAE0432C9E5C7397123465E3'; From = 'onnx__enhance__scunet__scunet_color-PSNR.onnx' },
    @{ File = 'deblurring_nafnet_2025may.onnx'; Size = 91736251; Sha = '07263F416FEBECCE10193DD648E950B22E397CF521EEDAB1A114EF77B2BC9587'; From = 'deblurring_nafnet_2025may.onnx' },
    @{ File = '1x-Fatality-DeBlur.onnx'; Size = 33456842; Sha = 'EA7B0D0D873151265ED096A55F9911240A7EF0B66DB419C6F6912F2CF0C94888'; From = 'upscalers__1x-Fatality-DeBlur.onnx' },
    @{ File = 'fbcnn_color_fp16.onnx'; Size = 143910675; Sha = '1A678FF4F721B557FD8A7E560B99CB94BA92F201545C7181C703E7808B93E922'; From = 'onnx__enhance__fbcnn__fbcnn_color_fp16.onnx' },
    @{ File = '1x_SBDV-DeJPEG-Lite_130000_G.ort'; Size = 11070576; Sha = '3039271C69E3F5B3CA9AF3673BEA98749DFFA9331930F88D057047B57D6001DC'; From = 'onnx__enhance__other-models__1x_SBDV-DeJPEG-Lite_130000_G.ort' },
    @{ File = 'zero_dcepp.onnx'; Size = 52261; Sha = '8A78B1D5DD66DAE64A12B87E9908215D70FC9AE941DD55006B2BEEBDF9C510A3'; From = 'zero_dcepp.onnx' },
    @{ File = '1xOverExposureCorrection_compact-fp16.onnx'; Size = 2391605; Sha = '8FEF8E73062D2EFF56AACEA17CAA1162B094A8C8A8010F51084C7E2CF9403DED'; From = 'onnx__enhance__other-models__nanomodels__1xOverExposureCorrection_compact-fp16.onnx' },
    @{ File = 'x4-UltraSharpV2_Lite_fp16_op17.ort'; Size = 16055408; Sha = 'F65092E0EE88C41BDBB1EB633AA4014479599228C150F796E85D429AEA4D43A0'; From = 'onnx__enhance__upscale__x4-UltraSharpV2_Lite_fp16_op17.ort' },
    @{ File = 'RealESRGAN-x4v3.ort'; Size = 2621440; Sha = '8DBD9C316F436C6E1D35A11ED29DBEA0CE8F5B5B3EF082C9358EC93603A0398B'; From = 'onnx__enhance__upscale__RealESRGAN-x4v3.ort' },
    @{ File = 'RealESRGAN_x2plus.ort'; Size = 35456784; Sha = 'CD6986AC4BD2D10D460C281DCD4F1DF638FDDB241F4810B53CB0EB98CFB420CD'; From = 'onnx__enhance__upscale__RealESRGAN_x2plus.ort' },
    @{ File = 'birefnet_swin_tiny.ort'; Size = 247356800; Sha = '46512AE91E17171C09476E3154FA2F2F8B0A557B3C8E9C91C10D11F35BC3F70C'; From = 'birefnet_swin_tiny.ort' },
    @{ File = 'LaMa_dynamic.onnx'; Size = 205294245; Sha = 'A1A100B4302C9C3E68BAC108A6B7D4BA640061C41D8AEED7F28DAEA067CD71C8'; From = 'onnx__inpaint__lama__LaMa_dynamic.onnx' },
    @{ File = 'depth_anything_v2_small.onnx'; Size = 99060839; Sha = 'AFB6A5C28F3B6BF1618C6E43F02073EF9DFDC70E937502D51603E57B0A1DF10C'; From = 'onnx__model.onnx' },
    @{ File = 'bisenet_resnet_18.onnx'; Size = 53205356; Sha = '2218B6183C26CA5C83303232D682A536C670C13EA9695F716C777D1F244EEFE9'; From = 'bisenet_resnet_18.onnx' },
    @{ File = 'sam2.1_encoder.onnx'; Size = 109473919; Sha = '4FDA6E68561E27808CEDFFA8689749A622BBA5F11BA66F4CA4E3A8A9F6360DB5'; From = 'encoder.onnx' },
    @{ File = 'sam2.1_decoder.onnx'; Size = 20655795; Sha = '0AE944E08E55814C19AFA4D143EF07B1A3DBAD2DECD77C15EC3AB220B9F57247'; From = 'decoder.onnx' },
    @{ File = '4x-UltraSharpV2_fp32_op17.onnx'; Size = 51800517; Sha = '6C0201E3403745F39A9AA5273C50ED084CF6C4AF5A71A4654C30252CF19BF0A5'; From = '4x-UltraSharpV2_fp32_op17.onnx' },
    @{ File = 'RealESRGAN_x4plus.onnx'; Size = 66864303; Sha = '35904BC848990977376BA0A15744EA8F387D668FFF1AE6F8860F88CC508303BB'; From = 'RealESRGAN_x4plus.onnx' },
    @{ File = 'birefnet_general.onnx'; Size = 972666916; Sha = '58F621F00F5D756097615970A88A791584600DCF7C45B18A0A6267535A1EBD3C'; From = 'birefnet_general.onnx' },
    @{ File = 'depth_anything_v2_large.onnx'; Size = 1337368922; Sha = '36AB02FFA2094C74E00EC3FD85CA6641811A91AC4F494A5812D193A3764A359B'; From = 'depth_anything_v2_large.onnx' },
    @{ File = 'ppocrv5_server_det.onnx'; Size = 88116791; Sha = '10803475A591F7DC623E24670FB5752EC94D39A1F8CF069AAC1B6F0CE19CFC85'; From = 'ppocrv5_server_det.onnx' },
    @{ File = 'grounding_dino_tiny.onnx'; Size = 718761381; Sha = '267C8B00D269DC2DDA0D8592812D3027ABD5FB59F1CABF8E3D56F8FDF07F68EC'; From = 'grounding_dino_tiny.onnx' },
    @{ File = 'retinexformer_lol_v2_real.onnx'; Size = 6717054; Sha = '22119F716526A25880F69465B36C55D776B5EBFA800862E09B660BEE2BA9FB93'; From = 'retinexformer_lol_v2_real.onnx' },
    @{ File = 'sam2.1_large_decoder.onnx'; Size = 21162352; Sha = '69359EF24477F4E5BA4DE16FDAF7D3C307275ECCE9116FDCB66AB2C951F4C41C'; From = 'sam2.1_large_decoder.onnx' },
    @{ File = 'sam2.1_large_encoder.onnx'; Size = 889896520; Sha = '104F089A280074567E2896DEB252D113F1FDB5B7855A19EA8AFF2365B60224B2'; From = 'sam2.1_large_encoder.onnx' }
)
$vvNeed = @($vvModels | Where-Object { $f = Join-Path $vvDir $_.File; -not ((Test-Path -LiteralPath $f) -and ((Get-Item -LiteralPath $f).Length -eq $_.Size)) })
if ($vvNeed.Count -eq 0) {
    Write-Host 'All of them are already on this PC: nothing to download.' -ForegroundColor Green
} else {
    $vvBytes = [long]0
    foreach ($m in $vvNeed) { $vvBytes += [long]$m.Size }
    $vvFree = Get-FreeGB $vvDir
    if ($vvFree -lt ([math]::Ceiling($vvBytes / 1GB) + 2)) {
        Write-Host "Skipping: not enough free disk space ($vvFree GB left). The models can be downloaded later inside Viper Vision." -ForegroundColor Yellow
    } else {
        $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
        $vvFailed = @()
        $n = 0
        foreach ($m in $vvNeed) {
            $n++
            $target = Join-Path $vvDir $m.File
            $part = $target + '.part'
            Write-Host ("[{0}/{1}] {2} ({3} MB)" -f $n, $vvNeed.Count, $m.File, [math]::Max(1, [math]::Round($m.Size / 1MB)))
            $ok = $false
            foreach ($try in 1, 2) {
                try {
                    if ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part).Length -gt $m.Size)) { Remove-Item -LiteralPath $part -Force }
                    if (-not ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part).Length -eq $m.Size))) {
                        if ($curl) { Invoke-Native { & $curl.Source -L --fail --progress-bar --retry 3 --connect-timeout 30 -C - -o $part ($vvUrl + $m.From) } }
                        else { Invoke-WebRequest -Uri ($vvUrl + $m.From) -OutFile $part -UseBasicParsing }
                    }
                    if ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part).Length -eq $m.Size) -and
                        ((Get-FileHash -LiteralPath $part -Algorithm SHA256).Hash -eq $m.Sha)) {
                        Move-Item -LiteralPath $part -Destination $target -Force
                        $ok = $true
                        break
                    }
                    # Wrong size or failed check: a full-size file that fails is thrown away, a short one is continued.
                    if ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part).Length -ge $m.Size)) { Remove-Item -LiteralPath $part -Force }
                } catch { }
            }
            if (-not $ok) { $vvFailed += $m.File }
        }
        if ($vvFailed.Count) {
            Write-Host ("These did not download: " + ($vvFailed -join ', ') + ". Run the installer again later, or download them inside Viper Vision (three dots > AI models).") -ForegroundColor Yellow
        } else { Write-Host 'All of Viper Vision''s AI models are in place.' -ForegroundColor Green }
    }
}

Write-Step 'Writing the app settings'
$envFile = Join-Path $AppDir '.env'
$example = Join-Path $AppDir '.env.example'
$lines = @()
if (Test-Path -LiteralPath $example) { $lines += Get-Content -LiteralPath $example }
$bytes = New-Object byte[] 24
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$adminPw = ([BitConverter]::ToString($bytes) -replace '-', '').ToLower()
$lines += ''
$lines += '# ---- Medusa AI Studio (written by install.ps1; later lines win) ----'
$lines += 'AUTH_ENABLED=false'
$lines += "APP_PORT=$Port"
$lines += 'ODYSSEUS_DATA_DIR=' + ($DataDir -replace '\\', '/')
$lines += 'ODYSSEUS_ADMIN_USER=owner'
$lines += "ODYSSEUS_ADMIN_PASSWORD=$adminPw"
$lines += 'LS_OLLAMA_URL=http://127.0.0.1:11434'
$lines += 'LS_MODEL_MAIN=' + $Models[0].Tag
$lines += 'LS_MODEL_VISION=' + $Models[1].Tag
$lines += 'LS_KEEP_ALIVE=30m'
$lines += "LS_SEARXNG_URL=http://127.0.0.1:$SearchPort"
[IO.File]::WriteAllText($envFile, (($lines -join "`r`n") + "`r`n"), $Utf8NoBom)

Write-Step 'Running first-time app setup'
$env:ODYSSEUS_SKIP_ADMIN_PROMPT = '1'
$env:ODYSSEUS_DATA_DIR = $DataDir   # setup.py reads this before it loads .env
Push-Location $AppDir
try { Invoke-Native { & $venvPy setup.py } } finally { Pop-Location }
if ($LASTEXITCODE -ne 0) { Fail 'The app''s first-time setup failed. Scroll up for the error.' }

# ---------------------------------------------------------------------------------------
Write-Step 'Setting up private web search (SearXNG in its own small Linux system)'
# Optional: if any of this fails, the app still works and web searches use DuckDuckGo only.
$searchOk = $false
$searchError = ''
$wsl = Join-Path $env:SystemRoot 'System32\wsl.exe'
$env:WSL_UTF8 = '1'
function Get-WslDistros {
    $out = Invoke-Native { & $wsl --list --quiet 2>$null }
    return @($out | ForEach-Object { ([string]$_) -replace "`0", '' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
}
function Test-Search {
    try { Invoke-WebRequest -Uri "http://127.0.0.1:$SearchPort/healthz" -UseBasicParsing -TimeoutSec 3 | Out-Null; return $true } catch { return $false }
}
# ExpressVPN and other VPNs leave WSL's own separate network connection with no internet, so
# private search could neither be set up nor reach the web. "Mirrored" networking makes WSL
# share Windows' connection, VPN included. It is a setting for all of WSL for this Windows
# user (%USERPROFILE%\.wslconfig); any file already there is kept and copied once to
# .wslconfig.before-medusa. Returns $true when the file was changed.
function Set-WslMirrored {
    $path = Join-Path $env:USERPROFILE '.wslconfig'
    $text = ''
    if (Test-Path -LiteralPath $path) { $text = [IO.File]::ReadAllText($path) }
    if ($text -match '(?im)^[ \t]*networkingMode[ \t]*=[ \t]*mirrored[ \t]*\r?$') { return $false }
    if ($text.Trim() -and -not (Test-Path -LiteralPath "$path.before-medusa")) { Copy-Item -LiteralPath $path -Destination "$path.before-medusa" }
    $lines = @($text -split "\r?\n")
    $out = New-Object System.Collections.Generic.List[string]
    if ($text -match '(?im)^[ \t]*networkingMode[ \t]*=') {
        foreach ($l in $lines) { if ($l -match '^[ \t]*networkingMode[ \t]*=') { $out.Add('networkingMode=mirrored') } else { $out.Add($l) } }
    } elseif ($text -match '(?im)^[ \t]*\[wsl2\][ \t]*\r?$') {
        foreach ($l in $lines) { $out.Add($l); if ($l -match '^[ \t]*\[wsl2\][ \t]*$') { $out.Add('networkingMode=mirrored') } }
    } else {
        foreach ($l in $lines) { $out.Add($l) }
        if ($text.Trim()) { $out.Add('') }
        $out.Add('[wsl2]'); $out.Add('networkingMode=mirrored')
    }
    [IO.File]::WriteAllText($path, ((($out -join "`r`n").Trim()) + "`r`n"), (New-Object System.Text.UTF8Encoding($false)))
    return $true
}
try {
    if (-not (Test-Path -LiteralPath $wsl)) { throw 'Windows Subsystem for Linux is not available on this PC' }
    if ((Get-WslDistros) -notcontains $SearchDistro) {
        $rootfs = Join-Path $TempDir 'ubuntu-24.04-wsl-rootfs.tar.gz'
        $have = (Test-Path -LiteralPath $rootfs) -and ((Get-FileHash -LiteralPath $rootfs -Algorithm SHA256).Hash -eq $RootfsSha256.ToUpper())
        if (-not $have) {
            Write-Host 'Downloading a minimal Ubuntu 24.04 image from ubuntu.com (about 340 MB)...'
            Invoke-WebRequest -Uri $RootfsUrl -OutFile $rootfs -UseBasicParsing
            if ((Get-FileHash -LiteralPath $rootfs -Algorithm SHA256).Hash -ne $RootfsSha256.ToUpper()) {
                Remove-Item -LiteralPath $rootfs -Force
                throw 'the Ubuntu image did not match its published checksum'
            }
        }
        $vmDir = Join-Path $InstallDir 'search-vm'
        if (Test-Path -LiteralPath $vmDir) { Remove-Item -LiteralPath $vmDir -Recurse -Force }   # leftovers of a failed attempt
        New-Item -ItemType Directory -Force -Path $vmDir | Out-Null
        Write-Host "Creating the private '$SearchDistro' Linux system..."
        Invoke-Native { & $wsl --import $SearchDistro $vmDir $rootfs --version 2 }
        if ((Get-WslDistros) -notcontains $SearchDistro) {
            Write-Host 'WSL 2 was not available; trying WSL 1 instead...' -ForegroundColor Yellow
            Invoke-Native { & $wsl --import $SearchDistro $vmDir $rootfs --version 1 }
        }
        if ((Get-WslDistros) -notcontains $SearchDistro) { throw 'WSL could not create the Linux system (virtualization may be turned off in the BIOS)' }
    }
    if (Set-WslMirrored) {
        Write-Host 'Set WSL to share the Windows network connection (so private search works with a VPN). Restarting WSL...'
        Invoke-Native { & $wsl --shutdown | Out-Null }
        Start-Sleep -Seconds 3
    }
    foreach ($f in 'setup.sh', 'run.sh') {
        $txt = [IO.File]::ReadAllText((Join-Path $SourceDir "search\$f"))
        $txt | & $wsl -d $SearchDistro -u root --exec sh -c "mkdir -p /tmp/ls-search && tr -d '\r' > /tmp/ls-search/$f"
    }
    Write-Host 'Checking SearXNG inside it (a few minutes the first time, quick after that)...'
    Invoke-Native { & $wsl -d $SearchDistro -u root --exec bash /tmp/ls-search/setup.sh }
    if ($LASTEXITCODE -ne 0) { throw 'SearXNG setup failed inside the Linux system (if you use a VPN, pause it and run INSTALL.bat again)' }
    Invoke-Native { & $wsl --terminate $SearchDistro | Out-Null }   # applies the lock-down settings
    Start-Process -FilePath $wsl -ArgumentList @('-d', $SearchDistro, '-u', 'searxng', '--exec', '/opt/searxng/run.sh') -WindowStyle Hidden | Out-Null
    for ($i = 0; $i -lt 45 -and -not $searchOk; $i++) { Start-Sleep -Seconds 2; $searchOk = Test-Search }
    if (-not $searchOk) { throw "SearXNG started but cannot be reached at 127.0.0.1:$SearchPort" }
    Write-Host 'Private web search is ready (Google, Bing, Brave and DuckDuckGo, no accounts).' -ForegroundColor Green
} catch {
    $searchError = "$_"   # kept in install.json so the diagnostic log can say why
    Write-Host "Private web search was not set up: $_" -ForegroundColor Yellow
    Write-Host 'Everything else works. Web searches will use DuckDuckGo only; run INSTALL.bat again later to retry.' -ForegroundColor Yellow
}

# ---------------------------------------------------------------------------------------
Write-Step 'Checking Ollama (the local AI engine)'
$justInstalled = $false
$ollama = Find-Ollama
if (-not $ollama) {
    try { Install-Ollama; $justInstalled = $true } catch { Write-Host "Ollama installation error: $_" -ForegroundColor Red }
    $ollama = Find-Ollama
}
if (-not $ollama) { Fail 'Ollama could not be installed. Install it from https://ollama.com/download/windows and run INSTALL.bat again.' }
Write-Host "Ollama: $ollama" -ForegroundColor Green

Write-Step 'Tuning Ollama for your GPU + RAM'
# Ollama puts as many model layers as fit into GPU VRAM and runs the rest from RAM on the CPU.
# Flash attention + an 8-bit KV cache shrink the memory the conversation needs.
# A 32768-token window holds Demi's instructions, her tools and a long chat (measured: same speed
# and memory as 16384 on the test PC; the default was too small for them to fit). The app itself
# unloads the idle model when RAM runs short, and Ollama unloads a model after 30 idle minutes.
$desired = [ordered]@{
    'OLLAMA_NUM_PARALLEL'      = '1'
    'OLLAMA_MAX_LOADED_MODELS' = '2'
    'OLLAMA_FLASH_ATTENTION'   = '1'
    'OLLAMA_KV_CACHE_TYPE'     = 'q8_0'
    'OLLAMA_CONTEXT_LENGTH'    = '32768'
    'OLLAMA_KEEP_ALIVE'        = '30m'
    'OLLAMA_NO_CLOUD'          = '1'
}
$changed = $false
foreach ($k in $desired.Keys) {
    if ([Environment]::GetEnvironmentVariable($k, 'User') -ne $desired[$k]) {
        [Environment]::SetEnvironmentVariable($k, $desired[$k], 'User'); $changed = $true
    }
    Set-Item -Path ("Env:" + $k) -Value $desired[$k]
}
foreach ($scope in 'User', 'Machine') {
    $h = [Environment]::GetEnvironmentVariable('OLLAMA_HOST', $scope)
    if ($h -and $h -notmatch '^(https?://)?(127\.0\.0\.1|localhost|\[?::1\]?)(:\d+)?/?$') {
        Write-Host "WARNING: OLLAMA_HOST ($scope) is '$h', which can expose Ollama to your network." -ForegroundColor Yellow
        Write-Host '         Remove it in Windows Settings > System > About > Advanced system settings > Environment Variables.' -ForegroundColor Yellow
    }
}
if ($changed -and (Test-OllamaApi)) {
    Write-Host 'Restarting Ollama once so it picks up these settings (this only closes Ollama)...' -ForegroundColor Yellow
    if (-not (Restart-Ollama $ollama)) { Fail 'Ollama did not start again. Restart Windows, then run INSTALL.bat again.' }
}
if (-not (Start-OllamaService $ollama)) { Fail 'Ollama is installed but did not start. Restart Windows, then run INSTALL.bat again.' }
Write-Host 'Ollama is running (127.0.0.1 only).' -ForegroundColor Green

Write-Step 'Downloading the two AI models (the long step)'
$modelsDir = if ($env:OLLAMA_MODELS) { $env:OLLAMA_MODELS } else { Join-Path $env:USERPROFILE '.ollama\models' }
$installed = @(Get-InstalledModels)
$missing = @()
foreach ($m in $Models) {
    if ($installed -contains $m.Tag) { Write-Host "$($m.Label): already downloaded." -ForegroundColor Green; continue }
    $freeGB = Get-FreeGB $modelsDir
    if ($freeGB -lt ($m.SizeGB + 5)) {
        Write-Host "Skipping $($m.Label): it needs about $($m.SizeGB + 5) GB free, only $freeGB GB left." -ForegroundColor Yellow
        $missing += $m.Label; continue
    }
    Write-Host "Downloading $($m.Label), about $($m.SizeGB) GB. If it stops, run INSTALL.bat again to resume." -ForegroundColor Yellow
    Invoke-Native { & $ollama pull $m.Tag }
    if ($LASTEXITCODE -ne 0 -and -not $justInstalled) {
        # Usually means the installed Ollama is too old for this model: update it once and retry.
        Write-Host 'The download failed. Updating Ollama to the newest version and trying again...' -ForegroundColor Yellow
        try { Install-Ollama; $justInstalled = $true; $ollama = Find-Ollama; [void](Start-OllamaService $ollama) } catch { Write-Host "Ollama update failed: $_" -ForegroundColor Red }
        Invoke-Native { & $ollama pull $m.Tag }
    }
    if ($LASTEXITCODE -eq 0) { Write-Host "$($m.Label): done." -ForegroundColor Green }
    else { Write-Host "Could not download $($m.Label)." -ForegroundColor Yellow; $missing += $m.Label }
}

Write-Step 'Optional: the Unfiltered chat model'
$haveUnf = @(Get-InstalledModels) | Where-Object { $_ -like '*qwen3.6-abliterated*' } | Select-Object -First 1
if ($haveUnf) {
    Write-Host "Unfiltered model: already downloaded ($haveUnf)." -ForegroundColor Green
} else {
    Write-Host 'The app has an "Unfiltered" switch next to the chat box. It swaps text chats to an uncensored'
    Write-Host "community build of the chat model (about $UnfilteredSizeGB GB more disk). It is unofficial, a little less"
    Write-Host 'accurate, and easier to talk into things, so leave it off unless you want it. You can add it later'
    Write-Host 'by running INSTALL.bat again.'
    $ans = Read-Host 'Download the Unfiltered model now? (y/N)'
    if ($ans -match '^(y|yes)$') {
        $freeGB = Get-FreeGB $modelsDir
        if ($freeGB -lt ($UnfilteredSizeGB + 5)) {
            Write-Host "Skipped: it needs about $($UnfilteredSizeGB + 5) GB free, only $freeGB GB left." -ForegroundColor Yellow
        } else {
            $gotUnf = $false
            foreach ($t in $UnfilteredTags) {
                Write-Host "Trying $t ..." -ForegroundColor Yellow
                Invoke-Native { & $ollama pull $t }
                if ($LASTEXITCODE -eq 0) { $gotUnf = $true; Write-Host 'Unfiltered model: done.' -ForegroundColor Green; break }
            }
            if (-not $gotUnf) { Write-Host 'Could not download the Unfiltered model. Everything else works; the switch stays greyed out.' -ForegroundColor Yellow }
        }
    } else {
        Write-Host 'Skipped. The Unfiltered switch stays greyed out until you add it.'
    }
}

# Version 3.15 downloaded a comparison model for Demi Lab. It lost the comparison, so free its disk space.
if (@(Get-InstalledModels) -contains $OldTrialTag) {
    Write-Host "Removing the old comparison model ($OldTrialTag, about 14 GB)..." -ForegroundColor Yellow
    Invoke-Native { & $ollama rm $OldTrialTag }
}

# ---------------------------------------------------------------------------------------
Write-Step 'Creating shortcuts'
$cfg = [ordered]@{ port = $Port; ollama = $ollama; python = $venvPy; version = '3.65'; odysseus = $OdyCommit; search = $searchOk; searchError = $searchError; searchDistro = $SearchDistro; searchPort = $SearchPort }
[IO.File]::WriteAllText((Join-Path $InstallDir 'install.json'), ($cfg | ConvertTo-Json), $Utf8NoBom)
$psExe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
$shell = New-Object -ComObject WScript.Shell
$programs = [Environment]::GetFolderPath('Programs')
$appIcon = Join-Path $InstallDir 'medusa.ico'
try { Copy-Item -LiteralPath (Join-Path $AppDir 'localstudio\static\brand\medusa.ico') -Destination $appIcon -Force } catch {}
# The app used to be called Local AI Studio: remove those shortcuts so only the new ones remain.
foreach ($old in @((Join-Path ([Environment]::GetFolderPath('Desktop')) 'Local AI Studio.lnk'), (Join-Path $programs 'Local AI Studio.lnk'), (Join-Path $programs 'Stop Local AI Studio.lnk'))) {
    if (Test-Path -LiteralPath $old) { Remove-Item -LiteralPath $old -Force -ErrorAction SilentlyContinue }
}
$links = @(
    @{ Path = (Join-Path ([Environment]::GetFolderPath('Desktop')) "$AppName.lnk"); Script = 'START.ps1'; Desc = 'Medusa AI Studio - private local AI chat'; Icon = 'app' },
    @{ Path = (Join-Path $programs "$AppName.lnk");                                    Script = 'START.ps1'; Desc = 'Medusa AI Studio - private local AI chat'; Icon = 'app' },
    @{ Path = (Join-Path $programs "Stop $AppName.lnk");                               Script = 'STOP.ps1';  Desc = 'Stop Medusa AI Studio and free its memory'; Icon = 93 },
    @{ Path = (Join-Path ([Environment]::GetFolderPath('Desktop')) 'Demi Lab.lnk');    Script = 'DEMI-LAB.ps1'; Desc = 'Demi Lab - watch Claude test and tune Demi'; Icon = 'app' },
    @{ Path = (Join-Path $programs 'Demi Lab.lnk');                                    Script = 'DEMI-LAB.ps1'; Desc = 'Demi Lab - watch Claude test and tune Demi'; Icon = 'app' }
)
foreach ($l in $links) {
    try {
        $s = $shell.CreateShortcut($l.Path)
        $s.TargetPath = $psExe
        $s.Arguments = '-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + (Join-Path $InstallDir $l.Script) + '"'
        $s.WorkingDirectory = $InstallDir
        $s.Description = $l.Desc
        if ($l.Icon -eq 'app' -and (Test-Path -LiteralPath $appIcon)) { $s.IconLocation = "$appIcon,0" }
        elseif ($l.Icon -eq 'app') { $s.IconLocation = "$env:SystemRoot\System32\imageres.dll,76" }
        else { $s.IconLocation = "$env:SystemRoot\System32\imageres.dll,$($l.Icon)" }
        $s.WindowStyle = 7
        $s.Save()
    } catch { Write-Host "Could not create shortcut $($l.Path); START.bat in $InstallDir still works." -ForegroundColor Yellow }
}

# Sharp taskbar icon: point any pinned Medusa shortcut (pinned from the Start menu or from the
# running window) at the new multi-size icon, drop the app window's cached favicon so it loads
# the new one, and ask Windows to refresh its icon cache.
if (Test-Path -LiteralPath $appIcon) {
    $pinDir = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'
    $appWin = (Join-Path $InstallDir 'data\app-window').ToLower()
    if (Test-Path -LiteralPath $pinDir) {
        foreach ($pin in @(Get-ChildItem -LiteralPath $pinDir -Filter '*.lnk' -ErrorAction SilentlyContinue)) {
            try {
                $ps = $shell.CreateShortcut($pin.FullName)
                $a = ([string]$ps.Arguments).ToLower()
                if ($a.Contains($appWin) -or $a.Contains((Join-Path $InstallDir 'START.ps1').ToLower())) {
                    $ps.IconLocation = "$appIcon,0"; $ps.Save(); Write-Host '  updated the pinned taskbar icon'
                }
            } catch {}
        }
    }
}
foreach ($fav in @('Favicons', 'Favicons-journal')) {
    $fp = Join-Path $InstallDir "data\app-window\Default\$fav"
    if (Test-Path -LiteralPath $fp) { Remove-Item -LiteralPath $fp -Force -ErrorAction SilentlyContinue }
}
try { Start-Process -FilePath (Join-Path $env:SystemRoot 'System32\ie4uinit.exe') -ArgumentList '-show' -WindowStyle Hidden -ErrorAction Stop } catch {}

# Tidy up old downloads: delete earlier Medusa AI Studio / Local AI Studio ZIPs and their extracted
# folders, plus this version's ZIP. This version's extracted folder is in use while the installer runs,
# so it is deleted a few seconds after the installer closes. The installed app is never touched.
Write-Step 'Removing old installer downloads...'
$zipPatterns = @('Medusa_AI_Studio_v*_Windows*.zip', 'LocalAIStudio_v*_Windows*.zip')
$dirPatterns = @('Medusa_AI_Studio_v*_Windows*', 'LocalAIStudio_v*', 'MedusaAIStudio', 'LocalAIStudio')
function Test-NameLike([string]$name, [string[]]$patterns) { foreach ($pt in $patterns) { if ($name -like $pt) { return $true } }; return $false }
function Test-PackageFolder([string]$dir) {
    $cands = @($dir) + @(Get-ChildItem -LiteralPath $dir -Directory -Force -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
    foreach ($d in $cands) {
        if ((Test-Path -LiteralPath (Join-Path $d 'INSTALL.bat')) -and (Test-Path -LiteralPath (Join-Path $d 'install.ps1'))) { return $true }
    }
    return $false
}
function Test-Protected([string]$path) {
    $full = [IO.Path]::GetFullPath($path).TrimEnd('\') + '\'
    $inst = [IO.Path]::GetFullPath($InstallDir).TrimEnd('\') + '\'
    return ($full.StartsWith($inst, [StringComparison]::OrdinalIgnoreCase) -or $inst.StartsWith($full, [StringComparison]::OrdinalIgnoreCase))
}
$srcFull = [IO.Path]::GetFullPath($SourceDir).TrimEnd('\')
$curTop = $null
if (-not (Test-Protected $srcFull)) {
    $parent = Split-Path -Parent $srcFull
    if ($parent -and (Test-NameLike (Split-Path -Leaf $parent) $dirPatterns) -and -not (Test-Protected $parent)) { $curTop = $parent } else { $curTop = $srcFull }
}
$downloads = $null
try { $downloads = (New-Object -ComObject Shell.Application).NameSpace('shell:Downloads').Self.Path } catch {}
if (-not $downloads) { $downloads = Join-Path $env:USERPROFILE 'Downloads' }
$roots = @($downloads, [Environment]::GetFolderPath('Desktop'), [Environment]::GetFolderPath('MyDocuments'))
if ($curTop) { $roots += (Split-Path -Parent $curTop) }
$roots = @($roots | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | ForEach-Object { [IO.Path]::GetFullPath($_).TrimEnd('\') } | Select-Object -Unique)
$removed = 0
foreach ($root in $roots) {
    foreach ($item in @(Get-ChildItem -LiteralPath $root -Force -ErrorAction SilentlyContinue)) {
        $full = $item.FullName.TrimEnd('\')
        if (Test-Protected $full) { continue }
        if ($curTop -and $full -eq $curTop) { continue }
        if ($curTop -and ($curTop + '\').StartsWith($full + '\', [StringComparison]::OrdinalIgnoreCase)) { continue }
        $ok = $false
        if (-not $item.PSIsContainer) { $ok = Test-NameLike $item.Name $zipPatterns }
        elseif (Test-NameLike $item.Name $dirPatterns) { $ok = Test-PackageFolder $full }
        if (-not $ok) { continue }
        try { Remove-Item -LiteralPath $full -Recurse -Force -ErrorAction Stop; Write-Host "  removed $full"; $removed++ }
        catch { Write-Host "  could not remove $full (it may be open somewhere); you can delete it yourself." -ForegroundColor Yellow }
    }
}
if ($removed -eq 0) { Write-Host '  nothing old to remove.' }
if ($curTop -and (Test-PackageFolder $curTop)) { Write-Host "  this installer's folder ($curTop) will be removed after the installer closes." }

Write-Step 'Done!'
if ($missing.Count -gt 0) {
    Write-Host ('These models are not downloaded yet: ' + ($missing -join ', ')) -ForegroundColor Yellow
    Write-Host 'Free some disk space or check your connection, then run INSTALL.bat again; it resumes where it stopped.' -ForegroundColor Yellow
}
Write-Host 'Medusa AI Studio is starting now. Next time, use the "Medusa AI Studio" icon on your desktop or in the Start menu.' -ForegroundColor Green
Write-Host "Your chats, memory and settings are stored in $DataDir"
Write-Host 'To close the app and free its memory, use "Stop Medusa AI Studio" in the Start menu.'
try { Stop-Transcript | Out-Null } catch {}
Start-Process -FilePath $psExe -ArgumentList ('-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + (Join-Path $InstallDir 'START.ps1') + '"')
Start-Sleep -Seconds 3
# Demi Lab too, but only when it has been set up (otherwise it would just show a "not set up" message).
$labData = Join-Path $DataDir 'demi-lab'
if ((Test-Path -LiteralPath (Join-Path $labData 'config.json')) -and (Test-Path -LiteralPath (Join-Path $labData 'key.dat'))) {
    Write-Host 'Demi Lab is starting too.' -ForegroundColor Green
    Start-Process -FilePath $psExe -ArgumentList ('-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + (Join-Path $InstallDir 'DEMI-LAB.ps1') + '"')
}
# Delete this installer's own extracted folder once INSTALL.bat has closed (it is in use until then).
if ($curTop -and (Test-Path -LiteralPath $curTop) -and (Test-PackageFolder $curTop)) {
    $esc = $curTop.Replace("'", "''")
    $cmd = "for (`$i = 0; `$i -lt 90; `$i++) { Start-Sleep -Seconds 2; try { Remove-Item -LiteralPath '$esc' -Recurse -Force -ErrorAction Stop } catch {}; if (-not (Test-Path -LiteralPath '$esc')) { break } }"
    $enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($cmd))
    Start-Process -FilePath $psExe -WorkingDirectory $env:TEMP -WindowStyle Hidden -ArgumentList ('-NoProfile -ExecutionPolicy Bypass -EncodedCommand ' + $enc)
}

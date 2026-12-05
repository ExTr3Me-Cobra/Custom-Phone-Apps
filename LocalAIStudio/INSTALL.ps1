# Local AI Studio 2.0 - Windows installer and updater. Safe to run again at any time:
# it keeps your data, skips what is already installed and resumes interrupted downloads.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # makes Invoke-WebRequest much faster on PowerShell 5.1
try { [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12 } catch {}

$InstallDir = Join-Path $env:LOCALAPPDATA 'LocalBankingAI'   # same folder as v1.x, so existing data is kept
$TempDir    = Join-Path $env:TEMP 'LocalAIStudio-Setup'
$SourceDir  = Split-Path -Parent $MyInvocation.MyCommand.Path
$PyVersion  = '3.12.10'
$Models = @(
    @{ Id = 'fast';    Tag = 'qwen3.6:35b-a3b'; Label = 'Qwen3.6 35B-A3B (fast, recommended)'; SizeGB = 23 },
    @{ Id = 'quality'; Tag = 'qwen3.8:27b';     Label = 'Qwen3.8 27B (max quality, slower)';   SizeGB = 18 }
)
$Utf8NoBom = New-Object System.Text.UTF8Encoding $false

function Write-Step([string]$m) { Write-Host "`n==> $m" -ForegroundColor Cyan }
function Fail([string]$m) {
    Write-Host "`nINSTALLATION STOPPED: $m" -ForegroundColor Red
    Write-Host 'Fix the problem above, then double-click INSTALL.bat again. Nothing you already have is lost.' -ForegroundColor Yellow
    Write-Host "Details are saved in $InstallDir\logs\install.log"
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
function Test-Python([string]$Exe, [string[]]$Pre = @()) {
    if (-not $Exe) { return $false }
    if (($Exe -like '*\*') -and -not (Test-Path -LiteralPath $Exe)) { return $false }
    try {
        Invoke-Native { & $Exe @Pre -c 'import sys, sqlite3; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)' 2>$null | Out-Null }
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
function Get-InstalledModels([string]$Exe) {
    try { return (Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 5 -UseBasicParsing).models | ForEach-Object { $_.name } } catch { return @() }
}

# ---------------------------------------------------------------------------------------
New-Item -ItemType Directory -Force -Path $InstallDir, $TempDir, (Join-Path $InstallDir 'data'), (Join-Path $InstallDir 'logs') | Out-Null
try { Start-Transcript -Path (Join-Path $InstallDir 'logs\install.log') -Append | Out-Null } catch {}

Write-Host '============================================================' -ForegroundColor Green
Write-Host '              LOCAL AI STUDIO 2.0 - INSTALLER' -ForegroundColor Green
Write-Host '============================================================' -ForegroundColor Green
Write-Host 'Installs a private AI chat app that runs entirely on this PC.'
Write-Host 'Internet is only needed now, for Python, Ollama and the AI models.'
Write-Host 'Nothing you type into the app, and no bank file, is ever sent anywhere.'
if ($env:OS -ne 'Windows_NT') { Fail 'This installer is for Windows 10/11.' }

$required = @('app.py', 'static\index.html', 'static\app.js', 'static\style.css', 'START.bat', 'CHECK_GPU_SPLIT.bat', 'README.txt', 'VERSION.txt')
foreach ($f in $required) {
    if (-not (Test-Path -LiteralPath (Join-Path $SourceDir $f))) { Fail "The package is missing $f. Right-click the ZIP, choose 'Extract All', and run INSTALL.bat from the extracted folder." }
}
# Files from a downloaded ZIP carry the 'downloaded from the internet' mark; clear it on our own files.
Get-ChildItem -LiteralPath $SourceDir -Recurse -File -ErrorAction SilentlyContinue | Unblock-File -ErrorAction SilentlyContinue

Write-Step 'Checking this PC'
$ramGB = 0
try { $ramGB = [math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB) ; Write-Host "System RAM: $ramGB GB" } catch { Write-Host 'Could not read the amount of RAM; continuing.' -ForegroundColor Yellow }
$gpuInfo = $null
$smi = Get-Command nvidia-smi.exe -ErrorAction SilentlyContinue
if ($smi) {
    $gpuInfo = Invoke-Native { & $smi.Source --query-gpu=name,memory.total --format=csv,noheader,nounits 2>$null | Select-Object -First 1 }
}
if ($gpuInfo) { Write-Host "NVIDIA GPU: $gpuInfo (MiB of VRAM)" }
else { Write-Host 'No NVIDIA GPU detected (or no NVIDIA driver). The models will still run, on the CPU, but slowly.' -ForegroundColor Yellow }
if ($ramGB -gt 0 -and $ramGB -lt 32) {
    Write-Host 'WARNING: Less than 32 GB RAM. The 23 GB / 18 GB models may not load; close other apps before chatting.' -ForegroundColor Yellow
}

Write-Step 'Copying Local AI Studio'
$sameDir = ((Resolve-Path -LiteralPath $SourceDir).Path.TrimEnd('\') -eq (Resolve-Path -LiteralPath $InstallDir).Path.TrimEnd('\'))
foreach ($old in @('index.html', 'python.path', 'python.args')) {   # v1.x leftovers
    $p = Join-Path $InstallDir $old; if (Test-Path -LiteralPath $p) { Remove-Item -LiteralPath $p -Force }
}
New-Item -ItemType Directory -Force -Path (Join-Path $InstallDir 'static') | Out-Null
foreach ($f in $required + @('INSTALL.bat', 'INSTALL.ps1', 'REVIEW.md')) {
    $src = Join-Path $SourceDir $f
    if ((-not $sameDir) -and (Test-Path -LiteralPath $src)) { Copy-Item -LiteralPath $src -Destination (Join-Path $InstallDir $f) -Force }
}
Write-Host "Installed to $InstallDir" -ForegroundColor Green

Write-Step 'Setting up Python'
$pyDir = Join-Path $InstallDir 'python'
$pyExe = Join-Path $pyDir 'python.exe'
if (-not (Test-Python $pyExe)) {
    Write-Host "Downloading a private copy of Python $PyVersion from python.org (about 11 MB; does not touch any other Python)..."
    $zip = Join-Path $TempDir "python-$PyVersion-embed-amd64.zip"
    try {
        Invoke-WebRequest -Uri "https://www.python.org/ftp/python/$PyVersion/python-$PyVersion-embed-amd64.zip" -OutFile $zip -UseBasicParsing
        if (Test-Path -LiteralPath $pyDir) { Remove-Item -LiteralPath $pyDir -Recurse -Force }
        Expand-Archive -LiteralPath $zip -DestinationPath $pyDir -Force
        $sig = Get-AuthenticodeSignature -FilePath $pyExe
        if ($sig.Status -ne 'Valid' -or $sig.SignerCertificate.Subject -notlike '*Python Software Foundation*') {
            Remove-Item -LiteralPath $pyDir -Recurse -Force
            throw 'python.exe is not signed by the Python Software Foundation'
        }
    } catch { Write-Host "Private Python setup did not work ($_). Looking for an installed Python instead." -ForegroundColor Yellow }
}
$pythonExe = $null; $pythonPre = @()
if (Test-Python $pyExe) { $pythonExe = $pyExe }
else {
    Refresh-Path
    $cands = @((Join-Path $env:LOCALAPPDATA 'Programs\Python\Python313\python.exe'), (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python312\python.exe'),
               (Join-Path $env:ProgramFiles 'Python313\python.exe'), (Join-Path $env:ProgramFiles 'Python312\python.exe'))
    foreach ($c in $cands) { if (Test-Python $c) { $pythonExe = $c; break } }
    if (-not $pythonExe) {
        $cmd = Get-Command python.exe -ErrorAction SilentlyContinue
        if ($cmd -and $cmd.Source -notlike '*WindowsApps*' -and (Test-Python $cmd.Source)) { $pythonExe = $cmd.Source }
    }
    if (-not $pythonExe) {
        $py = Get-Command py.exe -ErrorAction SilentlyContinue
        if ($py -and (Test-Python $py.Source @('-3'))) { $pythonExe = $py.Source; $pythonPre = @('-3') }
    }
    if (-not $pythonExe) {
        $winget = Get-Command winget.exe -ErrorAction SilentlyContinue
        if ($winget) {
            Write-Host 'Installing Python 3.12 with Windows Package Manager...'
            Invoke-Native { & $winget.Source install --id Python.Python.3.12 --exact --silent --scope user --accept-source-agreements --accept-package-agreements }
            Refresh-Path
            foreach ($c in $cands) { if (Test-Python $c) { $pythonExe = $c; break } }
        }
    }
}
if (-not $pythonExe) { Fail 'Python could not be set up. Install Python 3.12 from https://www.python.org/downloads/windows/ and run INSTALL.bat again.' }
Write-Host "Python: $pythonExe $($pythonPre -join ' ')" -ForegroundColor Green

Write-Step 'Checking Ollama (the local AI engine)'
$justInstalled = $false
$ollama = Find-Ollama
if (-not $ollama) {
    try { Install-Ollama; $justInstalled = $true } catch { Write-Host "Ollama installation error: $_" -ForegroundColor Red }
    $ollama = Find-Ollama
}
if (-not $ollama) { Fail 'Ollama could not be installed. Install it from https://ollama.com/download/windows and run INSTALL.bat again.' }
Write-Host "Ollama: $ollama" -ForegroundColor Green
[IO.File]::WriteAllText((Join-Path $InstallDir 'ollama.path'), $ollama, $Utf8NoBom)

Write-Step 'Tuning Ollama for GPU + CPU (hybrid) inference'
# Ollama puts as many model layers as fit into GPU VRAM and runs the rest from system RAM on the CPU.
# Flash attention + an 8-bit KV cache shrink the memory the conversation needs, which leaves room for
# more model layers on the GPU. One request and one loaded model at a time keep RAM use predictable.
$desired = [ordered]@{
    'OLLAMA_NUM_PARALLEL'      = '1'
    'OLLAMA_MAX_LOADED_MODELS' = '1'
    'OLLAMA_FLASH_ATTENTION'   = '1'
    'OLLAMA_KV_CACHE_TYPE'     = 'q8_0'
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

Write-Step 'Downloading the AI models'
$modelsDir = if ($env:OLLAMA_MODELS) { $env:OLLAMA_MODELS } else { Join-Path $env:USERPROFILE '.ollama\models' }
$installed = @(Get-InstalledModels $ollama)
$okModels = @()
foreach ($m in $Models) {
    if ($installed -contains $m.Tag) { Write-Host "$($m.Label): already downloaded." -ForegroundColor Green; $okModels += $m.Id; continue }
    try { $freeGB = [math]::Floor((New-Object System.IO.DriveInfo([IO.Path]::GetPathRoot($modelsDir))).AvailableFreeSpace / 1GB) } catch { $freeGB = 999 }
    if ($freeGB -lt ($m.SizeGB + 5)) {
        Write-Host "Skipping $($m.Label): it needs about $($m.SizeGB + 5) GB free, only $freeGB GB left. You can download it later from the app." -ForegroundColor Yellow
        continue
    }
    Write-Host "Downloading $($m.Label), about $($m.SizeGB) GB. This is the long step; if it stops, run INSTALL.bat again to resume." -ForegroundColor Yellow
    Invoke-Native { & $ollama pull $m.Tag }
    if ($LASTEXITCODE -ne 0 -and -not $justInstalled) {
        # Usually means the installed Ollama is too old for this model: update it once and retry.
        Write-Host 'The download failed. Updating Ollama to the newest version and trying again...' -ForegroundColor Yellow
        try { Install-Ollama; $justInstalled = $true; $ollama = Find-Ollama; [void](Start-OllamaService $ollama) } catch { Write-Host "Ollama update failed: $_" -ForegroundColor Red }
        Invoke-Native { & $ollama pull $m.Tag }
    }
    if ($LASTEXITCODE -eq 0) { $okModels += $m.Id; Write-Host "$($m.Label): done." -ForegroundColor Green }
    else { Write-Host "Could not download $($m.Label). You can retry later from the app (Download button) or by running INSTALL.bat." -ForegroundColor Yellow }
}
if ($okModels.Count -eq 0) { Fail 'No AI model could be downloaded. Check your internet connection and free disk space, then run INSTALL.bat again.' }

# Pick the active model: keep the user's choice if that model is installed, else the first one that is.
$settingsPath = Join-Path $InstallDir 'data\settings.json'
$settings = $null
if (Test-Path -LiteralPath $settingsPath) { try { $settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json } catch { $settings = $null } }
if (-not $settings) { $settings = [pscustomobject]@{ model = $okModels[0] } }
if (-not ($settings.PSObject.Properties.Name -contains 'model')) { $settings | Add-Member -NotePropertyName model -NotePropertyValue $okModels[0] }
if ($okModels -notcontains $settings.model) { $settings.model = $okModels[0] }
[IO.File]::WriteAllText($settingsPath, ($settings | ConvertTo-Json -Depth 5), $Utf8NoBom)

Write-Step 'Creating shortcuts'
$appPy = Join-Path $InstallDir 'app.py'
$argLine = (@($pythonPre) + @('"' + $appPy + '"')) -join ' '
$shell = New-Object -ComObject WScript.Shell
$startMenu = Join-Path ([Environment]::GetFolderPath('Programs')) 'Local AI Studio.lnk'
foreach ($lnk in @((Join-Path ([Environment]::GetFolderPath('Desktop')) 'Local AI Studio.lnk'), $startMenu)) {
    try {
        $s = $shell.CreateShortcut($lnk)
        $s.TargetPath = $pythonExe
        $s.Arguments = $argLine
        $s.WorkingDirectory = $InstallDir
        $s.Description = 'Local AI Studio - private local AI chat'
        $s.IconLocation = "$env:SystemRoot\System32\imageres.dll,76"
        $s.Save()
    } catch { Write-Host "Could not create shortcut $lnk; START.bat in $InstallDir still works." -ForegroundColor Yellow }
}
$legacy = Join-Path ([Environment]::GetFolderPath('Desktop')) 'Local Banking AI.lnk'
if (Test-Path -LiteralPath $legacy) { Remove-Item -LiteralPath $legacy -Force -ErrorAction SilentlyContinue }

Write-Step 'Done!'
Write-Host 'Local AI Studio is starting now. Next time, use the "Local AI Studio" icon on your desktop or in the Start menu.' -ForegroundColor Green
Write-Host 'Switch between the fast model and Qwen3.8 27B with the Model menu at the top right of the app.'
Write-Host "Your data (optional bank imports) is stored in $InstallDir\data"
try { Stop-Transcript | Out-Null } catch {}
Start-Process -FilePath $pythonExe -ArgumentList $argLine -WorkingDirectory $InstallDir
Start-Sleep -Seconds 4

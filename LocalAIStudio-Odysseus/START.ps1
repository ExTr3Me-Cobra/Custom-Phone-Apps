# Medusa AI Studio - start the app in the background and open it in its own window.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
# -Headless: start the app with no window and no pop-ups. Used by the phone keeper when a paired
# phone opens Medusa while it is not running on this PC.
param([switch]$Headless)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$shell = New-Object -ComObject WScript.Shell
function Show-Message([string]$m, [int]$icon = 48, [int]$secs = 0) { if (-not $Headless) { [void]$shell.Popup($m, $secs, 'Medusa AI Studio', $icon) } }

$cfgPath = Join-Path $Root 'install.json'
if (-not (Test-Path -LiteralPath $cfgPath)) { Show-Message 'Medusa AI Studio is not fully installed yet. Run INSTALL.bat again.'; exit 1 }
$cfg = Get-Content -LiteralPath $cfgPath -Raw | ConvertFrom-Json
$port = [int]$cfg.port
$url = "http://127.0.0.1:$port/"
$appDir = Join-Path $Root 'app'
$logDir = Join-Path $Root 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Test-App {
    try { $r = Invoke-WebRequest -Uri ($url + 'lo/api/state') -UseBasicParsing -TimeoutSec 3; return ($r.StatusCode -eq 200 -and $r.Content -like '*internet*') } catch { return $false }
}
function Test-OllamaApi {
    try { Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 3 -UseBasicParsing | Out-Null; return $true } catch { return $false }
}

# The app opens in its own window (Edge "app" mode): no tabs or address bar, a private
# profile kept apart from your normal browser (no extensions, no sync, no history), and
# no internet at all: every connection except to this PC goes to a dead-end proxy.
$profileDir = Join-Path $Root 'data\app-window'
function Find-Edge {
    foreach ($b in @(${env:ProgramFiles(x86)}, $env:ProgramFiles, $env:LOCALAPPDATA)) {
        if (-not $b) { continue }
        $e = Join-Path $b 'Microsoft\Edge\Application\msedge.exe'
        if (Test-Path -LiteralPath $e) { return $e }
    }
    return $null
}
function Open-AppWindow {
    $edge = Find-Edge
    if (-not $edge) { Start-Process $url; return $false }   # no Edge: fall back to the default browser
    $edgeArgs = @("--app=$url", "--user-data-dir=`"$profileDir`"", '--window-size=900,560', '--window-position=40,10',
                  '--proxy-server=http://127.0.0.1:9', '--proxy-bypass-list=127.0.0.1;localhost',
                  '--no-first-run', '--no-default-browser-check', '--disable-sync', '--disable-extensions',
                  '--disable-background-networking', '--disable-component-update', '--disable-background-mode')
    Start-Process -FilePath $edge -ArgumentList $edgeArgs | Out-Null
    return $true
}
function Get-WindowProcs {
    $needle = $profileDir.ToLower()
    return @(Get-CimInstance Win32_Process -Filter "Name = 'msedge.exe'" -ErrorAction SilentlyContinue |
             Where-Object { ([string]$_.CommandLine).ToLower().Contains($needle) })
}
$iconHelper = Join-Path $Root 'window-icon.ps1'
if (Test-Path -LiteralPath $iconHelper) { try { . $iconHelper } catch {} }
function Update-Icon { if (Get-Command Set-MedusaWindowIcon -ErrorAction SilentlyContinue) { Set-MedusaWindowIcon (Get-WindowProcs) (Join-Path $Root 'medusa.ico') } }
# Closing the app window stops the app and unloads the AI models (frees RAM and VRAM).
function Wait-WindowThenStop {
    for ($i = 0; $i -lt 15 -and (Get-WindowProcs).Count -eq 0; $i++) { Start-Sleep -Seconds 1 }
    if ((Get-WindowProcs).Count -eq 0) { return }   # could not see the window: leave the app running
    while ((Get-WindowProcs).Count -gt 0) { Update-Icon; Start-Sleep -Seconds 3 }
    & (Join-Path $Root 'STOP.ps1') -Quiet
}

# Only one Medusa. Clicking the icon several times queues up here: the first click starts the app,
# and the others wait for it and then bring the same window forward instead of opening more.
$launching = $null
try {
    $launching = New-Object System.Threading.Mutex($false, 'Local\MedusaAIStudio-Launch')
    try { [void]$launching.WaitOne(240000) } catch [System.Threading.AbandonedMutexException] { }
} catch {}
function Complete-Launch { if ($script:launching) { try { $script:launching.ReleaseMutex() } catch {}; $script:launching = $null } }
function Show-ExistingWindow {
    $procs = Get-WindowProcs
    if ($procs.Count -eq 0) { return $false }
    foreach ($p in $procs) { try { if ($shell.AppActivate([int]$p.ProcessId)) { break } } catch {} }
    return $true
}

if (Test-App) {
    if ($Headless) { exit 0 }
    # Already running. If its window is open, bring that forward; otherwise open the one window.
    if (Show-ExistingWindow) { exit 0 }
    $opened = Open-AppWindow
    for ($i = 0; $i -lt 10 -and (Get-WindowProcs).Count -eq 0; $i++) { Start-Sleep -Seconds 1 }
    Complete-Launch
    # Closing this window closes Medusa completely, however it was started (the phone keeper stays).
    if ($opened) { Wait-WindowThenStop }
    exit 0
}

# 1. Ollama (the AI engine)
if (-not (Test-OllamaApi)) {
    $exe = $cfg.ollama
    if (-not $exe -or -not (Test-Path -LiteralPath $exe)) { $exe = Join-Path $env:LOCALAPPDATA 'Programs\Ollama\ollama.exe' }
    $tray = Join-Path (Split-Path -Parent $exe) 'ollama app.exe'
    if (Test-Path -LiteralPath $tray) { Start-Process -FilePath $tray | Out-Null }
    elseif (Test-Path -LiteralPath $exe) { Start-Process -FilePath $exe -ArgumentList 'serve' -WindowStyle Hidden | Out-Null }
    else { Show-Message 'Ollama is not installed. Run INSTALL.bat again.'; exit 1 }
}

# 1b. Private web search (SearXNG in its own Linux system). Optional: without it, searches use DuckDuckGo.
if ($cfg.search -and $cfg.searchDistro) {
    $sport = if ($cfg.searchPort) { [int]$cfg.searchPort } else { 8888 }
    $up = $false
    try { Invoke-WebRequest -Uri "http://127.0.0.1:$sport/healthz" -UseBasicParsing -TimeoutSec 2 | Out-Null; $up = $true } catch {}
    if (-not $up) {
        $wsl = Join-Path $env:SystemRoot 'System32\wsl.exe'
        try { Start-Process -FilePath $wsl -ArgumentList @('-d', [string]$cfg.searchDistro, '-u', 'searxng', '--exec', '/opt/searxng/run.sh') -WindowStyle Hidden | Out-Null } catch {}
    }
}

# 2. Make sure nothing else is using the app's port.
$busy = $null
try { $busy = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue } catch {}
if ($busy) {
    Start-Sleep -Seconds 3
    if (Test-App) { if (-not $Headless) { [void](Open-AppWindow) }; exit 0 }
    Show-Message "Another program is already using port $port, so Medusa AI Studio cannot start. Close that program or restart Windows, then try again."
    exit 1
}

# 3. The app server (only reachable from this PC: 127.0.0.1).
$py = $cfg.python
if (-not $py -or -not (Test-Path -LiteralPath $py)) { $py = Join-Path $Root 'venv\Scripts\python.exe' }
if (-not (Test-Path -LiteralPath $py)) { Show-Message 'The app is not fully installed. Run INSTALL.bat again.'; exit 1 }
Start-Process -FilePath $py -ArgumentList @('-m', 'uvicorn', 'app:app', '--host', '127.0.0.1', '--port', "$port") `
    -WorkingDirectory $appDir -WindowStyle Hidden `
    -RedirectStandardOutput (Join-Path $logDir 'server.log') -RedirectStandardError (Join-Path $logDir 'server-errors.log') | Out-Null

# The "starting" note is shown by a separate hidden helper so that it does not hold up the launch.
if (-not $Headless) {
    try {
        Start-Process -FilePath 'powershell.exe' -WindowStyle Hidden -ArgumentList @('-NoProfile', '-NonInteractive', '-Command',
            "[void](New-Object -ComObject WScript.Shell).Popup('Medusa AI Studio is starting. Its window will open in a moment.', 4, 'Medusa AI Studio', 64)") | Out-Null
    } catch {}
}
$started = Get-Date
for ($i = 0; ((Get-Date) - $started).TotalSeconds -lt 180; $i++) {
    if (Test-App) {
        if ($Headless) { exit 0 }   # the phone keeper stops it again when nobody is using it
        $opened = Open-AppWindow
        for ($i = 0; $i -lt 10 -and (Get-WindowProcs).Count -eq 0; $i++) { Start-Sleep -Seconds 1 }
        Complete-Launch
        if ($opened) { Wait-WindowThenStop }
        exit 0
    }
    Start-Sleep -Milliseconds 400
}
Show-Message "Medusa AI Studio did not start within 3 minutes. Details are in $logDir\server-errors.log"
exit 1

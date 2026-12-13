# Local AI Studio - start the app in the background and open it in your browser.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$shell = New-Object -ComObject WScript.Shell
function Show-Message([string]$m, [int]$icon = 48, [int]$secs = 0) { [void]$shell.Popup($m, $secs, 'Local AI Studio', $icon) }

$cfgPath = Join-Path $Root 'install.json'
if (-not (Test-Path -LiteralPath $cfgPath)) { Show-Message 'Local AI Studio is not fully installed yet. Run INSTALL.bat again.'; exit 1 }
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

if (Test-App) { Start-Process $url; exit 0 }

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
    if (Test-App) { Start-Process $url; exit 0 }
    Show-Message "Another program is already using port $port, so Local AI Studio cannot start. Close that program or restart Windows, then try again."
    exit 1
}

# 3. The app server (only reachable from this PC: 127.0.0.1).
$py = $cfg.python
if (-not $py -or -not (Test-Path -LiteralPath $py)) { $py = Join-Path $Root 'venv\Scripts\python.exe' }
if (-not (Test-Path -LiteralPath $py)) { Show-Message 'The app is not fully installed. Run INSTALL.bat again.'; exit 1 }
Start-Process -FilePath $py -ArgumentList @('-m', 'uvicorn', 'app:app', '--host', '127.0.0.1', '--port', "$port") `
    -WorkingDirectory $appDir -WindowStyle Hidden `
    -RedirectStandardOutput (Join-Path $logDir 'server.log') -RedirectStandardError (Join-Path $logDir 'server-errors.log') | Out-Null

Show-Message 'Local AI Studio is starting. Your browser will open in a moment.' 64 3
for ($i = 0; $i -lt 90; $i++) {
    if (Test-App) { Start-Process $url; exit 0 }
    Start-Sleep -Seconds 2
}
Show-Message "Local AI Studio did not start within 3 minutes. Details are in $logDir\server-errors.log"
exit 1

# Medusa AI Studio - Demi Lab: start the test helper and open its live view window.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
# Closing its window closes Demi Lab completely and unloads the AI models.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$shell = New-Object -ComObject WScript.Shell
function Show-Message([string]$m, [int]$icon = 48, [int]$secs = 0) { [void]$shell.Popup($m, $secs, 'Demi Lab', $icon) }

$labDir = Join-Path $Root 'data\demi-lab'
$cfgPath = Join-Path $Root 'install.json'
$labCfg = Join-Path $labDir 'config.json'
$keyPath = Join-Path $labDir 'key.dat'
$script = Join-Path $Root 'lab\demi_lab.py'
if (-not (Test-Path -LiteralPath $cfgPath) -or -not (Test-Path -LiteralPath $script)) { Show-Message 'Medusa AI Studio is not fully installed. Run INSTALL.bat again.'; exit 1 }
if (-not (Test-Path -LiteralPath $labCfg) -or -not (Test-Path -LiteralPath $keyPath)) { Show-Message 'Demi Lab is not set up yet. Run DEMI-LAB-SETUP.bat first.'; exit 1 }
$cfg = Get-Content -LiteralPath $cfgPath -Raw | ConvertFrom-Json
$repo = [string](Get-Content -LiteralPath $labCfg -Raw | ConvertFrom-Json).repo
$urlFile = Join-Path $labDir 'window.url'
$profileDir = Join-Path $labDir 'window'
$logDir = Join-Path $Root 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Test-Lab([string]$u) {
    if (-not $u) { return $false }
    try { $r = Invoke-WebRequest -Uri $u -UseBasicParsing -TimeoutSec 3; return ($r.StatusCode -eq 200 -and $r.Content -like '*Demi Lab*') } catch { return $false }
}
function Find-Edge {
    foreach ($b in @(${env:ProgramFiles(x86)}, $env:ProgramFiles, $env:LOCALAPPDATA)) {
        if (-not $b) { continue }
        $e = Join-Path $b 'Microsoft\Edge\Application\msedge.exe'
        if (Test-Path -LiteralPath $e) { return $e }
    }
    return $null
}
# Same kind of window as Medusa itself: no tabs, a private profile, and no internet (only this PC).
function Open-Window([string]$u) {
    $edge = Find-Edge
    if (-not $edge) { Start-Process $u; return $false }
    $edgeArgs = @("--app=$u", "--user-data-dir=`"$profileDir`"", '--start-maximized',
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

# Already running? Just show its window.
$old = $null
if (Test-Path -LiteralPath $urlFile) { $old = (Get-Content -LiteralPath $urlFile -Raw).Trim() }
if (Test-Lab $old) { [void](Open-Window $old); exit 0 }
Remove-Item -LiteralPath $urlFile -Force -ErrorAction SilentlyContinue

# 1. Ollama (the AI engine)
function Test-OllamaApi { try { Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 3 -UseBasicParsing | Out-Null; return $true } catch { return $false } }
if (-not (Test-OllamaApi)) {
    $exe = $cfg.ollama
    if (-not $exe -or -not (Test-Path -LiteralPath $exe)) { $exe = Join-Path $env:LOCALAPPDATA 'Programs\Ollama\ollama.exe' }
    $tray = Join-Path (Split-Path -Parent $exe) 'ollama app.exe'
    if (Test-Path -LiteralPath $tray) { Start-Process -FilePath $tray | Out-Null }
    elseif (Test-Path -LiteralPath $exe) { Start-Process -FilePath $exe -ArgumentList 'serve' -WindowStyle Hidden | Out-Null }
    else { Show-Message 'Ollama is not installed. Run INSTALL.bat again.'; exit 1 }
    for ($i = 0; $i -lt 30 -and -not (Test-OllamaApi); $i++) { Start-Sleep -Seconds 2 }
}

# 2. The key (encrypted for this Windows account) is handed to the helper in memory only.
try {
    $secure = (Get-Content -LiteralPath $keyPath -Raw).Trim() | ConvertTo-SecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $token = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
} catch { Show-Message 'The saved key cannot be read. Run DEMI-LAB-SETUP.bat again.'; exit 1 }

$py = $cfg.python
if (-not $py -or -not (Test-Path -LiteralPath $py)) { $py = Join-Path $Root 'venv\Scripts\python.exe' }
if (-not (Test-Path -LiteralPath $py)) { Show-Message 'The app is not fully installed. Run INSTALL.bat again.'; exit 1 }

$env:DEMI_LAB_TOKEN = $token
$env:DEMI_LAB_REPO = $repo
$env:DEMI_LAB_DATA = $labDir
if ([int]$cfg.port -gt 0) { $env:DEMI_LAB_APP = "http://127.0.0.1:$([int]$cfg.port)" }
$env:PYTHONUNBUFFERED = '1'
try {
    $helper = Start-Process -FilePath $py -ArgumentList @('-I', "`"$script`"") -WorkingDirectory (Join-Path $Root 'lab') -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $logDir 'demi-lab.log') -RedirectStandardError (Join-Path $logDir 'demi-lab-errors.log')
} finally {
    Remove-Item Env:DEMI_LAB_TOKEN -ErrorAction SilentlyContinue
    $token = $null
}

$url = $null
for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Seconds 1
    if ($helper.HasExited) { break }
    if (Test-Path -LiteralPath $urlFile) { $url = (Get-Content -LiteralPath $urlFile -Raw).Trim(); if (Test-Lab $url) { break } else { $url = $null } }
}
if (-not $url) {
    if (-not $helper.HasExited) { Stop-Process -Id $helper.Id -Force -ErrorAction SilentlyContinue }
    Show-Message "Demi Lab did not start. Details are in $logDir\demi-lab-errors.log"
    exit 1
}

[void](Open-Window $url)

# Demi Lab shows an icon in the system tray (by the clock) while it runs. Closing its window closes
# Demi Lab completely: the helper stops, and the AI models are unloaded unless Medusa itself is open.
function Stop-Lab {
    if (-not $helper.HasExited) { Stop-Process -Id $helper.Id -Force -ErrorAction SilentlyContinue }
    foreach ($p in (Get-WindowProcs)) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
    Remove-Item -LiteralPath $urlFile -Force -ErrorAction SilentlyContinue
    # Free the memory the AI models use, unless Medusa's own window is open and using them.
    $medusaWindow = (Join-Path $Root 'data\app-window').ToLower()
    $medusaOpen = @(Get-CimInstance Win32_Process -Filter "Name = 'msedge.exe'" -ErrorAction SilentlyContinue |
                    Where-Object { ([string]$_.CommandLine).ToLower().Contains($medusaWindow) }).Count -gt 0
    if (-not $medusaOpen) {
        try {
            $ps = Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/ps' -TimeoutSec 3 -UseBasicParsing
            foreach ($m in @($ps.models)) {
                if ($m.name) {
                    $body = @{ model = $m.name; keep_alive = 0 } | ConvertTo-Json
                    Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/generate' -Method Post -Body $body -ContentType 'application/json' -TimeoutSec 20 -UseBasicParsing | Out-Null
                }
            }
        } catch {}
    }
}
try {
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    $tray = New-Object System.Windows.Forms.NotifyIcon
    $icoPath = Join-Path $Root 'medusa.ico'
    if (Test-Path -LiteralPath $icoPath) { $tray.Icon = New-Object System.Drawing.Icon($icoPath) } else { $tray.Icon = [System.Drawing.SystemIcons]::Application }
    $tray.Text = 'Demi Lab (running)'
    $menu = New-Object System.Windows.Forms.ContextMenuStrip
    $miOpen = $menu.Items.Add('Open Demi Lab')
    $miQuit = $menu.Items.Add('Quit Demi Lab')
    $tray.ContextMenuStrip = $menu
    $script:labUrl = $url
    $script:hadWindow = $false
    $openAction = { [void](Open-Window $script:labUrl) }
    $miOpen.add_Click($openAction)
    $tray.add_DoubleClick($openAction)
    $miQuit.add_Click({ $tray.Visible = $false; Stop-Lab; [System.Windows.Forms.Application]::Exit() })
    $tray.Visible = $true

    $timer = New-Object System.Windows.Forms.Timer
    $timer.Interval = 3000
    $timer.add_Tick({
        if ($helper.HasExited) { $tray.Visible = $false; Stop-Lab; [System.Windows.Forms.Application]::Exit(); return }
        $open = (Get-WindowProcs).Count -gt 0
        if ($open) { $script:hadWindow = $true; Update-Icon }
        elseif ($script:hadWindow) {
            # The window was closed: close Demi Lab completely.
            $timer.Stop(); $tray.Visible = $false; [System.Windows.Forms.Application]::Exit()
        }
    })
    $timer.Start()
    [System.Windows.Forms.Application]::Run()
    $timer.Stop(); $tray.Visible = $false; $tray.Dispose()
} catch {
    # No tray available: fall back to a plain message, and stop when it is dismissed.
    Show-Message 'Demi Lab is running. Click OK here to stop it.' 64
}
Stop-Lab

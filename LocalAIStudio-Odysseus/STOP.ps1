# Medusa AI Studio - stop the app and unload the AI models so their memory is freed.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
# -Everything also stops the phone keeper (the small helper that lets a paired phone start the app).
# The installer uses it so every file can be replaced.
param([switch]$Quiet, [switch]$Everything)
$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$port = 7420
try { $port = [int]((Get-Content -LiteralPath (Join-Path $Root 'install.json') -Raw | ConvertFrom-Json).port) } catch {}
$rootLow = $Root.ToLower()
$stopped = 0
# The app server, plus the helper processes it starts (file export, isolated web helper),
# all run from this folder. Nothing else is touched.
Get-CimInstance Win32_Process -Filter "Name = 'python.exe' OR Name = 'pythonw.exe'" -ErrorAction SilentlyContinue | ForEach-Object {
    $cmd = ([string]$_.CommandLine).ToLower()
    $exe = ([string]$_.ExecutablePath).ToLower()
    $ours = $cmd.Contains($rootLow) -or $exe.StartsWith($rootLow) -or ($cmd -like '*uvicorn*app:app*' -and $cmd -like "*--port $port*")
    if ($ours -and -not $Everything -and $cmd -like '*keeper.py*') { $ours = $false }   # the phone keeper stays
    if ($ours) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; $stopped++ }
}
# Close the app window (Edge running with the app's own private profile only).
$windowProfile = (Join-Path $Root 'data\app-window').ToLower()
Get-CimInstance Win32_Process -Filter "Name = 'msedge.exe'" -ErrorAction SilentlyContinue |
    Where-Object { ([string]$_.CommandLine).ToLower().Contains($windowProfile) } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
# Shut down the private web-search Linux system (frees its memory).
try {
    $distro = (Get-Content -LiteralPath (Join-Path $Root 'install.json') -Raw | ConvertFrom-Json).searchDistro
    if ($distro) { & (Join-Path $env:SystemRoot 'System32\wsl.exe') --terminate $distro 2>$null | Out-Null }
} catch {}
# Ask Ollama to unload any loaded model right away (Ollama itself keeps running, using almost no memory).
try {
    $ps = Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/ps' -TimeoutSec 3 -UseBasicParsing
    foreach ($m in @($ps.models)) {
        if ($m.name) {
            $body = @{ model = $m.name; keep_alive = 0 } | ConvertTo-Json
            Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/generate' -Method Post -Body $body -ContentType 'application/json' -TimeoutSec 20 -UseBasicParsing | Out-Null
        }
    }
} catch {}
if (-not $Quiet) {
    $msg = if ($stopped -gt 0) { 'Medusa AI Studio has been stopped and its AI models unloaded.' } else { 'Medusa AI Studio was not running. Any loaded AI models were unloaded.' }
    [void](New-Object -ComObject WScript.Shell).Popup($msg, 5, 'Medusa AI Studio', 64)
}

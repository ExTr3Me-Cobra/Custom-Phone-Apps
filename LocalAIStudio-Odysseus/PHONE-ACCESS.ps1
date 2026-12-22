# Medusa AI Studio - set up phone access (Tailscale) on this PC.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
#
# What this does:
#   1. Installs Tailscale (the free private network between your own devices), if it is missing.
#   2. Opens the Tailscale sign-in page, if this PC is not signed in yet.
#   3. Tells you what to click in Medusa next.
# It does NOT open Medusa to anyone: phone access stays off until you turn it on inside Medusa,
# and every phone still has to be paired with a one-time code.
$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'

function Find-Tailscale {
    $cmd = Get-Command tailscale.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)})) {
        if ($base) {
            $p = Join-Path $base 'Tailscale\tailscale.exe'
            if (Test-Path -LiteralPath $p) { return $p }
        }
    }
    return $null
}
function Get-TailscaleState([string]$exe) {
    try { return (& $exe status --json 2>$null | Out-String | ConvertFrom-Json) } catch { return $null }
}

Write-Host ''
Write-Host '  MEDUSA AI STUDIO - PHONE ACCESS SETUP' -ForegroundColor Green
Write-Host ''

$ts = Find-Tailscale
if (-not $ts) {
    Write-Host '==> Installing Tailscale' -ForegroundColor Cyan
    $winget = Get-Command winget.exe -ErrorAction SilentlyContinue
    if (-not $winget) {
        Write-Host 'Windows'' app installer (winget) is not available on this PC.' -ForegroundColor Yellow
        Write-Host 'Install Tailscale yourself from tailscale.com/download, then run this again.' -ForegroundColor Yellow
        Read-Host 'Press Enter to close'
        exit 1
    }
    & $winget.Source install --id Tailscale.Tailscale -e --accept-source-agreements --accept-package-agreements
    $ts = Find-Tailscale
    if (-not $ts) {
        Write-Host 'Tailscale did not install. Install it from tailscale.com/download, then run this again.' -ForegroundColor Yellow
        Read-Host 'Press Enter to close'
        exit 1
    }
} else {
    Write-Host 'Tailscale is already installed.' -ForegroundColor Green
}

$state = Get-TailscaleState $ts
if (-not $state -or $state.BackendState -ne 'Running') {
    Write-Host ''
    Write-Host '==> Signing this PC in to Tailscale' -ForegroundColor Cyan
    Write-Host 'A browser page opens. Sign in (a Google or Microsoft account works), then come back here.'
    & $ts up
    for ($i = 0; $i -lt 90; $i++) {
        $state = Get-TailscaleState $ts
        if ($state -and $state.BackendState -eq 'Running') { break }
        Start-Sleep -Seconds 2
    }
}

Write-Host ''
if ($state -and $state.BackendState -eq 'Running') {
    $name = ([string]$state.Self.DNSName).TrimEnd('.')
    Write-Host 'This PC is on your private network.' -ForegroundColor Green
    if ($name) { Write-Host "Private address: $name" }
    Write-Host ''
    Write-Host 'Next:' -ForegroundColor Cyan
    Write-Host '  1. On your phone, install Tailscale from the Play Store and sign in with the SAME account.'
    Write-Host '  2. In Medusa AI Studio on this PC, click the phone button (bottom left) and turn on Phone access.'
    Write-Host '     The first time, Tailscale may ask you to approve one thing in the browser: follow the link shown.'
    Write-Host '  3. Click "Pair a phone" and scan the code with the Medusa app.'
} else {
    Write-Host 'Tailscale is installed but this PC is not signed in yet.' -ForegroundColor Yellow
    Write-Host 'Open Tailscale from the Start menu, sign in, then run this again.' -ForegroundColor Yellow
}
Write-Host ''
Read-Host 'Press Enter to close'

# Cobra Keys Forge: installs or updates the PC helper for the Cobra Keys phone game.
#
# Paste this one line into PowerShell (it is safe to run again; that is also how you update):
#   irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/cobra-keys-app/pc/install.ps1 | iex
#
# It puts everything in %LOCALAPPDATA%\Cobra Keys Forge: its own Python with PyTorch, Demucs (splits a
# song into instruments), yt-dlp (downloads from YouTube), and ffmpeg + Deno (which yt-dlp needs).
# With an NVIDIA graphics card the splitting runs on the card; otherwise on the processor (slower).
# The set-up matches Basilisk 7's GPU pack (Python 3.11, PyTorch 2.7.1), so if that is installed most
# of the big download is already on this PC and is reused.

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'      # Invoke-WebRequest is many times faster without its progress bar
$source = 'https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/cobra-keys-app/pc'
$root = Join-Path $env:LOCALAPPDATA 'Cobra Keys Forge'
$bin = Join-Path $root 'bin'
$py = Join-Path $root 'env\Scripts\python.exe'
$pyw = Join-Path $root 'env\Scripts\pythonw.exe'
$ci = [bool]$env:COBRA_FORGE_CI               # the automatic check on GitHub: no shortcuts, no firewall rule

function Say($text) { Write-Host "`n== $text" -ForegroundColor Green }
function Check($what) { if ($LASTEXITCODE -ne 0) { throw "$what failed (exit code $LASTEXITCODE)." } }

New-Item -ItemType Directory -Force $root, $bin | Out-Null

Say 'Stopping the helper if it is running'
Get-CimInstance Win32_Process -Filter "Name like 'python%'" |
    Where-Object { $_.CommandLine -like '*Cobra Keys Forge*forge.py*' } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }

# ffmpeg, Deno and uv: taken from Basilisk 7 if it is installed, otherwise downloaded.
function Get-Tool($name, $url, $inside) {
    $dest = Join-Path $bin "$name.exe"
    if (Test-Path $dest) { return }
    $basilisk = Join-Path $env:ProgramFiles 'Basilisk 7'
    if (Test-Path $basilisk) {
        $found = Get-ChildItem $basilisk -Recurse -Filter "$name.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found) { Copy-Item $found.FullName $dest; Write-Host "   ${name}: copied from Basilisk 7"; return }
    }
    Write-Host "   ${name}: downloading"
    $zip = Join-Path $env:TEMP "cobra-forge-$name.zip"
    $out = Join-Path $env:TEMP "cobra-forge-$name"
    Invoke-WebRequest $url -OutFile $zip
    Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
    Expand-Archive $zip $out
    $exe = Get-ChildItem $out -Recurse -Filter "$name.exe" | Select-Object -First 1
    if (-not $exe) { throw "$name.exe was not in the download." }
    Copy-Item $exe.FullName $dest
    Remove-Item $zip, $out -Recurse -Force -ErrorAction SilentlyContinue
}

Say 'Getting the tools (ffmpeg, Deno, uv)'
Get-Tool 'uv' 'https://github.com/astral-sh/uv/releases/download/0.14.0/uv-x86_64-pc-windows-msvc.zip'
Get-Tool 'deno' 'https://github.com/denoland/deno/releases/download/v2.9.9/deno-x86_64-pc-windows-msvc.zip'
Get-Tool 'ffmpeg' 'https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-n8.1-latest-win64-gpl-8.1.zip'
$uv = Join-Path $bin 'uv.exe'

Say 'Setting up Python'
if (-not (Test-Path $py)) {
    & $uv venv --python 3.11 (Join-Path $root 'env'); Check 'Setting up Python'
}

$nvidia = $false
if (-not $env:COBRA_FORGE_CPU) {
    $nvidia = [bool](Get-CimInstance Win32_VideoController | Where-Object { $_.Name -match 'NVIDIA' })
}
$index = if ($nvidia) { 'cu118' } else { 'cpu' }
if ($nvidia) { Say 'Installing PyTorch for your NVIDIA card (a few GB the first time; reused if Basilisk 7 already fetched it)' }
else { Say 'Installing PyTorch for the processor (no NVIDIA card found, so splitting will be slower)' }
& $uv pip install --python $py 'torch==2.7.1' 'torchaudio==2.7.1' --index-url "https://download.pytorch.org/whl/$index"
Check 'Installing PyTorch'

Say 'Installing Demucs (instrument splitter) and yt-dlp (YouTube downloader)'
& $uv pip install --python $py 'demucs==4.0.1' 'numpy' -U 'yt-dlp[default]'
Check 'Installing Demucs and yt-dlp'

Say 'Getting the helper program'
if ($env:COBRA_FORGE_SOURCE) { Copy-Item (Join-Path $env:COBRA_FORGE_SOURCE 'forge.py') (Join-Path $root 'forge.py') -Force }
else { Invoke-WebRequest "$source/forge.py" -OutFile (Join-Path $root 'forge.py') }

Say 'Trying it out (the first time this downloads the splitting model, about 55 MB)'
& $py (Join-Path $root 'forge.py') --selftest
Check 'The try-out'

if (-not $ci) {
    Say 'Letting phones on your home network reach it (Windows will ask for permission once)'
    $rule = "Remove-NetFirewallRule -DisplayName 'Cobra Keys Forge' -ErrorAction SilentlyContinue; " +
        "New-NetFirewallRule -DisplayName 'Cobra Keys Forge' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 47707 -RemoteAddress LocalSubnet -Profile Any | Out-Null; " +
        "New-NetFirewallRule -DisplayName 'Cobra Keys Forge' -Direction Inbound -Action Allow -Protocol UDP -LocalPort 47707 -RemoteAddress LocalSubnet -Profile Any | Out-Null"
    try { Start-Process powershell -Verb RunAs -WindowStyle Hidden -Wait -ArgumentList '-NoProfile', '-Command', $rule }
    catch { Write-Host '   Skipped. If the phone cannot find this PC, run this installer again and answer Yes.' -ForegroundColor Yellow }

    Say 'Adding shortcuts (Start menu, and start with Windows)'
    $shell = New-Object -ComObject WScript.Shell
    $forge = Join-Path $root 'forge.py'
    $links = @(
        @{ Path = (Join-Path ([Environment]::GetFolderPath('Programs')) 'Cobra Keys Forge.lnk'); Args = "`"$forge`" --open" },
        @{ Path = (Join-Path ([Environment]::GetFolderPath('Startup')) 'Cobra Keys Forge.lnk'); Args = "`"$forge`"" }
    )
    foreach ($l in $links) {
        $s = $shell.CreateShortcut($l.Path)
        $s.TargetPath = $pyw
        $s.Arguments = $l.Args
        $s.WorkingDirectory = $root
        $s.Description = 'Cobra Keys Forge: finds and splits songs for the Cobra Keys game'
        $s.Save()
    }

    Say 'Starting it'
    Start-Process $pyw -ArgumentList "`"$forge`"", '--open' -WorkingDirectory $root
    Write-Host "`nDone. A page with this PC's 6-digit code is opening in your browser." -ForegroundColor Green
    Write-Host 'On the phone: Cobra Keys > Settings (the cog) > PC helper > Find my PC, then type the code.'
    Write-Host ''
    Write-Host 'For the web version of the game (works away from home too): on that same page, paste your'
    Write-Host 'GitHub token into the "Song library" box and press Save. You only do this once.'
}
else { Write-Host "`nInstalled (check mode: no shortcuts, firewall rule or start)." }

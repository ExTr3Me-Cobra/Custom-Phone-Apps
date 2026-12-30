# Cobra Keys Forge: installs or updates the PC helper for the Cobra Keys phone game.
#
# Paste this one line into PowerShell (it is safe to run again; that is also how you update):
#   irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/cobra-keys-app/pc/install.ps1 | iex
#
# It puts everything in %LOCALAPPDATA%\Cobra Keys Forge: its own Python with PyTorch, Demucs (splits a
# song into instruments), yt-dlp (downloads from YouTube), and ffmpeg + Deno (which yt-dlp needs).
# The helper then lives as an icon next to the clock, starts with Windows, and Windows brings it back
# within a couple of minutes if it is ever closed.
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
$ci = [bool]$env:COBRA_FORGE_CI               # the automatic check on GitHub: no shortcuts

function Say($text) { Write-Host "`n== $text" -ForegroundColor Green }
function Check($what) { if ($LASTEXITCODE -ne 0) { throw "$what failed (exit code $LASTEXITCODE)." } }

New-Item -ItemType Directory -Force $root, $bin | Out-Null

Say 'Stopping the helper if it is running'
# First the task that brings it back, or Windows would start the old one again half way through.
if (-not $ci) {
    try { Unregister-ScheduledTask -TaskName 'Cobra Keys Forge' -Confirm:$false -ErrorAction Stop } catch { }
}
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
& $uv pip install --python $py 'demucs==4.0.1' 'numpy' -U 'yt-dlp[default,curl-cffi]'
Check 'Installing Demucs and yt-dlp'

# The icon next to the clock. Without these the helper still works, with its page in the browser instead.
Say 'Installing the parts for the icon next to the clock'
& $uv pip install --python $py 'pystray' 'Pillow' 'pywebpush'
$tray = ($LASTEXITCODE -eq 0)
if (-not $tray) { Write-Host '   That did not work. The helper will still run; its page opens in your browser instead.' -ForegroundColor Yellow }

# The line phones can keep to this PC. Without it the helper works as before, and phones ask GitHub.
Say 'Installing the message hub for phones'
& $uv pip install --python $py 'websockets>=15,<18'
if ($LASTEXITCODE -ne 0) { Write-Host '   That did not work. The helper will still run, without the hub.' -ForegroundColor Yellow }

Say 'Getting the helper program'
if ($env:COBRA_FORGE_SOURCE) { Copy-Item (Join-Path $env:COBRA_FORGE_SOURCE 'forge.py') (Join-Path $root 'forge.py') -Force }
else {
    # Fetched to one side first, so a download cut short never leaves half a helper behind.
    $fresh = Join-Path $root 'forge.py.new'
    Invoke-WebRequest "$source/forge.py" -OutFile $fresh
    if ((Get-Item $fresh).Length -lt 50000 -or -not (Select-String -Path $fresh -Pattern '^def main\(' -Quiet)) { throw 'The download of the helper was cut short. Run this again.' }
    Move-Item $fresh (Join-Path $root 'forge.py') -Force
}

Say 'Trying it out (the first time this downloads the splitting model, about 55 MB)'
& $py (Join-Path $root 'forge.py') --selftest
Check 'The try-out'

if ($tray) {
    Say 'Checking the helper can show its window and icon'
    & $py (Join-Path $root 'forge.py') --guicheck
    if ($LASTEXITCODE -ne 0) {
        $tray = $false
        Write-Host '   Not on this PC. The helper will still run; its page opens in your browser instead.' -ForegroundColor Yellow
    }
}

if (-not $ci) {
    # Only the old Android app reached this PC over the home network. The opening made for it is closed.
    if (Get-NetFirewallRule -DisplayName 'Cobra Keys Forge' -ErrorAction SilentlyContinue) {
        Say 'Closing the opening for the old Android app (Windows will ask for permission once)'
        try { Start-Process powershell -Verb RunAs -WindowStyle Hidden -Wait -ArgumentList '-NoProfile', '-Command', "Remove-NetFirewallRule -DisplayName 'Cobra Keys Forge'" }
        catch { Write-Host '   Skipped. That is fine: the helper no longer listens to the network anyway.' -ForegroundColor Yellow }
    }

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

    # Windows looks every two minutes and starts the helper if it is not running (a second start does
    # nothing at all when it already is). No administrator rights are needed for this.
    Say 'Making sure it always runs'
    try {
        $action = New-ScheduledTaskAction -Execute $pyw -Argument "`"$forge`"" -WorkingDirectory $root
        $trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(2) -RepetitionInterval (New-TimeSpan -Minutes 2)
        $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable `
            -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero)
        Register-ScheduledTask -TaskName 'Cobra Keys Forge' -Action $action -Trigger $trigger -Settings $settings `
            -Description 'Starts the Cobra Keys helper again if it was closed.' -Force -ErrorAction Stop | Out-Null
        Write-Host '   Done: if the helper is ever closed, Windows starts it again within two minutes.'
    }
    catch {
        Write-Host '   Windows would not let this be set up. The helper still starts every time you sign in,' -ForegroundColor Yellow
        Write-Host '   but if you close it, it stays closed until then (or until you open it from the Start menu).' -ForegroundColor Yellow
    }

    Say 'Starting it'
    Start-Process $pyw -ArgumentList "`"$forge`"", '--open' -WorkingDirectory $root
    if ($tray) {
        Write-Host "`nDone. The Cobra Keys helper window is opening." -ForegroundColor Green
        Write-Host 'From now on the helper lives next to the clock: click the small arrow (^) there to see its green'
        Write-Host 'snake icon. Click the icon to open the window again. Closing the window does not stop the helper.'
    }
    else {
        Write-Host "`nDone. The helper's page is opening in your browser." -ForegroundColor Green
    }
    Write-Host ''
    Write-Host 'If the song library is not connected yet: in that same window, paste your'
    Write-Host 'GitHub token into the "Song library" box and press Save. You only do this once.'
}
else { Write-Host "`nInstalled (check mode: no shortcuts or start)." }

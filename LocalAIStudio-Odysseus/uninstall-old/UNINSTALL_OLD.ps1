# Removes the OLD Local AI Studio 2.0 / Local Banking AI (the one with Money mode) completely.
# It does NOT touch the new Local AI Studio (Odysseus), Ollama itself, or anything in Downloads.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'

$OldDir     = Join-Path $env:LOCALAPPDATA 'LocalBankingAI'
$NewDir     = Join-Path $env:LOCALAPPDATA 'LocalAIStudio'
$OldOnly    = 'qwen3.8:27b'        # used only by the old app
$Shared     = 'qwen3.6:35b-a3b'    # also used by the new app
$newPresent = Test-Path -LiteralPath (Join-Path $NewDir 'install.json')
$marker     = '\localbankingai'

function Test-OllamaApi {
    try { Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 3 -UseBasicParsing | Out-Null; return $true } catch { return $false }
}
function Get-Models {
    try { return @((Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 5 -UseBasicParsing).models | ForEach-Object { $_.name }) } catch { return @() }
}
function Remove-Model([string]$Tag) {
    try {
        $body = @{ model = $Tag } | ConvertTo-Json
        Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/delete' -Method Delete -Body $body -ContentType 'application/json' -TimeoutSec 60 -UseBasicParsing | Out-Null
        Write-Host "  Removed AI model $Tag" -ForegroundColor Green
    } catch {
        # Fall back to Ollama's own command line.
        $exe = Join-Path $env:LOCALAPPDATA 'Programs\Ollama\ollama.exe'
        if (-not (Test-Path -LiteralPath $exe)) { $exe = Join-Path $env:ProgramFiles 'Ollama\ollama.exe' }
        if (Test-Path -LiteralPath $exe) { & $exe rm $Tag 2>&1 | Out-Null }
        if ((Get-Models) -contains $Tag) { Write-Host "  Could not remove $Tag. You can run:  ollama rm $Tag" -ForegroundColor Yellow }
        else { Write-Host "  Removed AI model $Tag" -ForegroundColor Green }
    }
}
function Test-OldShortcut([string]$Path, $Shell) {
    try {
        $s = $Shell.CreateShortcut($Path)
        $all = (($s.TargetPath, $s.Arguments, $s.WorkingDirectory) -join ' ').ToLower()
        return $all.Contains($marker)
    } catch { return $false }
}

Write-Host '============================================================' -ForegroundColor Cyan
Write-Host '   UNINSTALL THE OLD LOCAL AI STUDIO (with Money mode)' -ForegroundColor Cyan
Write-Host '============================================================' -ForegroundColor Cyan
Write-Host 'This permanently deletes:'
Write-Host "  - $OldDir"
Write-Host '      (the old program, its private Python, your imported bank data,'
Write-Host '       its saved chats, its browser window profile and its logs)'
Write-Host '  - shortcuts that open the old app (desktop, Start menu, taskbar)'
Write-Host "  - the AI model only the old app used: $OldOnly (about 18 GB)"
if ($newPresent) {
    Write-Host ''
    Write-Host 'Kept, because the new Local AI Studio uses them:' -ForegroundColor Green
    Write-Host "  - the $Shared model, Ollama, and Ollama's settings"
}
Write-Host ''
Write-Host 'Word files the old app saved in your Downloads folder are NOT deleted.'
Write-Host 'If you want to keep your old bank data, copy the "data" folder out of'
Write-Host "$OldDir first, then run this again."
Write-Host ''
if (-not (Test-Path -LiteralPath $OldDir)) { Write-Host "Note: $OldDir is already gone; the rest will still be cleaned up." -ForegroundColor Yellow }
$answer = Read-Host 'Type YES to uninstall the old app'
if ($answer -ne 'YES') { Write-Host 'Cancelled. Nothing was changed.'; exit 0 }

Write-Host "`n==> Closing the old app" -ForegroundColor Cyan
$n = 0
Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | ForEach-Object {
    $cmd = ([string]$_.CommandLine).ToLower()
    $exe = ([string]$_.ExecutablePath).ToLower()
    if ($_.ProcessId -ne $PID -and ($cmd.Contains($marker) -or $exe.Contains($marker))) {   # old app server and its Edge window
        Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; $n++
    }
}
Write-Host "  Closed $n process(es)."
Start-Sleep -Seconds 2

Write-Host "`n==> Removing shortcuts" -ForegroundColor Cyan
$shell = New-Object -ComObject WScript.Shell
$places = @([Environment]::GetFolderPath('Desktop'), [Environment]::GetFolderPath('Programs'),
            (Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'),
            (Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch'))
$removed = 0
foreach ($dir in $places) {
    if (-not $dir -or -not (Test-Path -LiteralPath $dir)) { continue }
    Get-ChildItem -LiteralPath $dir -Filter '*.lnk' -File -ErrorAction SilentlyContinue | ForEach-Object {
        if (Test-OldShortcut $_.FullName $shell) {
            Remove-Item -LiteralPath $_.FullName -Force -ErrorAction SilentlyContinue
            Write-Host "  Removed $($_.FullName)" -ForegroundColor Green; $removed++
        }
    }
}
if ($removed -eq 0) { Write-Host '  No old shortcuts found (the new app''s shortcuts were left alone).' }

Write-Host "`n==> Removing the old app's AI model" -ForegroundColor Cyan
if (-not (Test-OllamaApi)) {
    $exe = Join-Path $env:LOCALAPPDATA 'Programs\Ollama\ollama.exe'
    if (-not (Test-Path -LiteralPath $exe)) { $exe = Join-Path $env:ProgramFiles 'Ollama\ollama.exe' }
    if (Test-Path -LiteralPath $exe) {
        Start-Process -FilePath $exe -ArgumentList 'serve' -WindowStyle Hidden | Out-Null
        for ($i = 0; $i -lt 20 -and -not (Test-OllamaApi); $i++) { Start-Sleep -Seconds 1 }
    }
}
if (Test-OllamaApi) {
    $models = Get-Models
    if ($models -contains $OldOnly) { Remove-Model $OldOnly } else { Write-Host "  $OldOnly is not installed." }
    if (-not $newPresent -and ($models -contains $Shared)) {
        $a = Read-Host "The new app is not installed. Also remove $Shared (about 24 GB)? Type YES to remove"
        if ($a -eq 'YES') { Remove-Model $Shared } else { Write-Host "  Kept $Shared." }
    }
} else {
    Write-Host "  Ollama is not running or not installed, so no model was removed." -ForegroundColor Yellow
    Write-Host "  If it is installed, you can later run:  ollama rm $OldOnly" -ForegroundColor Yellow
}

Write-Host "`n==> Deleting the old app folder" -ForegroundColor Cyan
if (Test-Path -LiteralPath $OldDir) {
    for ($try = 1; $try -le 3 -and (Test-Path -LiteralPath $OldDir); $try++) {
        Remove-Item -LiteralPath $OldDir -Recurse -Force -ErrorAction SilentlyContinue
        if (Test-Path -LiteralPath $OldDir) { Start-Sleep -Seconds 3 }
    }
    if (Test-Path -LiteralPath $OldDir) {
        Write-Host "  Some files are still in use. Restart Windows and run this again to finish." -ForegroundColor Yellow
    } else { Write-Host "  Deleted $OldDir" -ForegroundColor Green }
} else { Write-Host '  Already gone.' }

# The old installer's leftover Python download (the new installer does not use it).
Get-ChildItem -LiteralPath (Join-Path $env:TEMP 'LocalAIStudio-Setup') -Filter 'python-*-embed-amd64.zip' -File -ErrorAction SilentlyContinue |
    Remove-Item -Force -ErrorAction SilentlyContinue
foreach ($t in @('LocalBankingAI', 'LocalBankingAI-Setup')) {
    $p = Join-Path $env:TEMP $t
    if (Test-Path -LiteralPath $p) { Remove-Item -LiteralPath $p -Recurse -Force -ErrorAction SilentlyContinue }
}

if (-not $newPresent) {
    Write-Host "`nNote: Ollama itself and its settings were left in place. If nothing else uses it," -ForegroundColor Yellow
    Write-Host 'uninstall Ollama from Windows Settings > Apps.' -ForegroundColor Yellow
}
Write-Host "`nDone. The old Local AI Studio has been removed." -ForegroundColor Green

# DRAFT (not reviewed). Runs as LRBox (S4U). Destructive cleanup with LRBox's own token only:
# shut WSL down, unregister every distro, delete its box folder (never following links).
$Wsl = "C:\Program Files\WSL\wsl.exe"
& $Wsl --shutdown 2>$null
foreach ($d in (& $Wsl --list --quiet 2>$null) -split "`r?`n" | ForEach-Object { ($_ -replace "`0", "").Trim() } | Where-Object { $_ }) {
    & $Wsl --unregister $d 2>$null | Out-Null
}
$dir = Join-Path $env:LOCALAPPDATA "lr-box"
if (Test-Path $dir) {
    Get-ChildItem $dir -Force -Recurse -Attributes !ReparsePoint -File | Remove-Item -Force -ErrorAction SilentlyContinue
}

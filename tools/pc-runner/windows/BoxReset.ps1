# Runs as LRBox (S4U). Destructive cleanup with LRBox's own token only:
# shut WSL down, unregister every distro, delete its box folder (never following links).
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"   # no user modules
$Wsl = "C:\Program Files\WSL\wsl.exe"
$env:WSL_UTF8 = "1"
& $Wsl --shutdown 2>$null
foreach ($d in (& $Wsl --list --quiet 2>$null) | ForEach-Object { ($_ -replace "`0", "").Trim() } | Where-Object { $_ -match '^[A-Za-z0-9._-]+$' }) {
    & $Wsl --unregister $d 2>$null | Out-Null
}
& $Wsl --shutdown 2>$null
$dir = Join-Path $env:USERPROFILE "AppData\Local\lr-box"
if (Test-Path $dir) {
    Get-ChildItem $dir -Force -Recurse -Attributes !ReparsePoint -File | Remove-Item -Force -ErrorAction SilentlyContinue
}

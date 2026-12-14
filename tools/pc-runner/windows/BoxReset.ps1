# Runs as LRBox (S4U). Destructive cleanup with LRBox's own token only:
# shut WSL down, unregister every distro, delete its box folder (never following links).
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"   # no user modules
$Wsl = "C:\Program Files\WSL\wsl.exe"
$env:WSL_UTF8 = "1"
# wsl.exe with a time limit (review Dec 14: a broken WSL hung these calls until the 30-min task limit).
function Wsl-Bounded([string[]]$a, [int]$sec) {
    try { $p = Start-Process -FilePath $Wsl -ArgumentList $a -NoNewWindow -PassThru; if (-not $p.WaitForExit($sec * 1000)) { try { $p.Kill() } catch { } } } catch { }
}
function Wsl-Lines([string[]]$a, [int]$sec) {
    try {
        $psi = New-Object System.Diagnostics.ProcessStartInfo $Wsl
        $psi.Arguments = $a -join ' '; $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
        $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
        $p = [System.Diagnostics.Process]::Start($psi); $o = $p.StandardOutput.ReadToEndAsync(); [void]$p.StandardError.ReadToEndAsync()
        if (-not $p.WaitForExit($sec * 1000)) { try { $p.Kill() } catch { }; return @() }
        if (-not $o.Wait(10000)) { return @() }   # review Dec 14: a child holding stdout must not block
        @($o.Result -split "`r?`n")
    } catch { @() }
}
# The live view's pictures (labels from the owner's photos) never outlive a box, even when BoxRun
# was stopped before its own cleanup (review Dec 6). First, before any wsl.exe call that could hang (review Dec 14). Entries removed without following links.
$live = "C:\LabelRescueRunner\status\live"
$d = Get-Item -LiteralPath $live -Force -ErrorAction SilentlyContinue
if ($d -and -not ($d.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    foreach ($f in @(Get-ChildItem -LiteralPath $live -Force)) {
        try {
            if ($f.PSIsContainer) { if ($f.Attributes -band [IO.FileAttributes]::ReparsePoint) { [IO.Directory]::Delete($f.FullName) } else { & cmd.exe /d /c rmdir /s /q "$($f.FullName)" 2>$null | Out-Null } }
            else { [IO.File]::Delete($f.FullName) }
        } catch { }
    }
}
Wsl-Bounded @("--shutdown") 120
foreach ($d in (Wsl-Lines @("--list", "--quiet") 120) | ForEach-Object { ($_ -replace "`0", "").Trim() } | Where-Object { $_ -match '^[A-Za-z0-9._-]+$' }) {
    Wsl-Bounded @("--unregister", $d) 300
}
Wsl-Bounded @("--shutdown") 120
$dir = Join-Path $env:USERPROFILE "AppData\Local\lr-box"
if (Test-Path $dir) {
    Get-ChildItem $dir -Force -Recurse -Attributes !ReparsePoint -File | Remove-Item -Force -ErrorAction SilentlyContinue
}

# CI only: put in place of BoxRun.ps1 by ci-test.ps1 and started by ci-helper.ps1 through the real
# \LabelRescue\BoxRun task, so it runs as LRBox. Checks what BoxRun's Assert-Sealed relies on, then
# connects to the job pipe at Identification level and says hello.
$ErrorActionPreference = "Continue"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$o = "C:\LabelRescueRunner\jobs\selftest.txt"     # the one file LRBox may write
function W($m) { Add-Content $o $m }
try {
    W "box user=$env:USERNAME profile=$env:USERPROFILE"
    $want = (Get-Content "C:\ProgramData\LabelRescueRunner\wslconfig.sha256").Trim()
    W "box wslconfig $(if ((Get-FileHash (Join-Path $env:USERPROFILE '.wslconfig') -Algorithm SHA256).Hash -eq $want) { 'ok' } else { 'CHANGED' })"
    W "box image readable $(Test-Path 'C:\Program Files\LabelRescueRunner\lr-rootfs.tar.gz')"
    try { "x" | Set-Content (Join-Path $env:USERPROFILE "ci-root-write.txt") -ErrorAction Stop; W "box profile root WRITABLE (bad)" } catch { W "box profile root read-only (ok)" }
    try { Get-Content "C:\LabelRescueRunner\secrets\token_read" -ErrorAction Stop | Out-Null; W "box can read tokens (bad)" } catch { W "box can't read tokens (ok)" }
    $c = New-Object System.IO.Pipes.NamedPipeClientStream(".", "LabelRescueRunnerJob", [System.IO.Pipes.PipeDirection]::InOut,
        [System.IO.Pipes.PipeOptions]::None, [System.Security.Principal.TokenImpersonationLevel]::Identification)
    $c.Connect(30000); $bw = New-Object IO.BinaryWriter($c); $bw.Write([int32]0x5842524C); $bw.Flush(); Start-Sleep 3; $c.Dispose()
    W "box pipe sent"
} catch { W "box error: $($_.Exception.Message)" }

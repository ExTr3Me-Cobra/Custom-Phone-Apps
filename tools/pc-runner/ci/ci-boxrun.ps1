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
    $cfg = Join-Path $env:USERPROFILE ".wslconfig"; $hit = @()
    try { "x" | Add-Content $cfg -ErrorAction Stop; $hit += "write" } catch { }
    try { Rename-Item $cfg ".wslconfig.old" -ErrorAction Stop; $hit += "rename" } catch { }
    try { Remove-Item $cfg -Force -ErrorAction Stop; $hit += "delete" } catch { }
    try { $a = Get-Acl $cfg; $a.SetAccessRuleProtection($false, $true); Set-Acl $cfg $a -ErrorAction Stop; $hit += "permissions" } catch { }
    W "box .wslconfig $(if ($hit.Count) { 'CHANGED: ' + ($hit -join ', ') + ' (bad)' } else { 'locked (ok)' })"
    try { $a = Get-Acl $env:USERPROFILE; $a.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule("Everyone", "FullControl", "Allow"))); Set-Acl $env:USERPROFILE $a -ErrorAction Stop; W "box changed its profile root permissions (bad)" } catch { W "box can't change its profile root permissions (ok)" }
    try { Get-Content "C:\LabelRescueRunner\secrets\token_read" -ErrorAction Stop | Out-Null; W "box can read tokens (bad)" } catch { W "box can't read tokens (ok)" }
    $c = New-Object System.IO.Pipes.NamedPipeClientStream(".", "LabelRescueRunnerJob", [System.IO.Pipes.PipeDirection]::InOut,
        [System.IO.Pipes.PipeOptions]::None, [System.Security.Principal.TokenImpersonationLevel]::Identification)
    $c.Connect(30000); $bw = New-Object IO.BinaryWriter($c); $bw.Write([int32]0x5842524C); $bw.Flush(); Start-Sleep 3; $c.Dispose()
    W "box pipe sent"
} catch { W "box error: $($_.Exception.Message)" }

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
    # The same calls BoxRun's Write-Live/Clear-Live make; each step reported, with the ACLs on failure.
    $lf = "C:\LabelRescueRunner\status\live\ci.txt"; $step = "create"
    try { [IO.File]::WriteAllBytes($lf, [byte[]](120)); $step = "replace"; [IO.File]::WriteAllBytes($lf, [byte[]](121)); $step = "delete"; [IO.File]::Delete($lf); W "box can write the live folder (ok)" }
    catch { W "box can't write the live folder ($step): $($_.Exception.Message) | folder: $((icacls 'C:\LabelRescueRunner\status\live') -join ' ; ') | file: $((icacls $lf 2>&1) -join ' ; ') | me: $((whoami /groups /fo csv 2>&1 | Select-String 'Label|Mandatory|Restricted') -join ' ; ')" }
    try { "x" | Set-Content "C:\LabelRescueRunner\status\status.txt" -ErrorAction Stop; W "box can write the helper's status (bad)" } catch { W "box can't write the helper's status (ok)" }
    # Attacks the audit must catch (ci-test.ps1 checks, then removes them as administrator).
    try { "not a hive" | Set-Content (Join-Path $env:USERPROFILE "NTUSER.MAN") -ErrorAction Stop; W "box planted NTUSER.MAN" } catch { W "box couldn't plant NTUSER.MAN: $($_.Exception.Message)" }
    $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $svc = New-Object -ComObject Schedule.Service; $svc.Connect()
    $how = ""
    foreach ($lt in 2, 3) {   # S4U, then interactive token
        try {
            $d = $svc.NewTask(0); $d.Settings.Enabled = $false
            $act = $d.Actions.Create(0); $act.Path = "cmd.exe"; $act.Arguments = "/c exit 0"
            $d.Principal.UserId = $me; $d.Principal.LogonType = $lt
            [void]$svc.GetFolder("\").RegisterTaskDefinition("LRBoxPlanted", $d, 6, $null, $null, $lt, "D:P(A;;FA;;;$me)")
            $how = "logon type $lt"; break
        } catch { $how = "refused: $($_.Exception.Message)" }
    }
    W "box planted task: $how"
    $c = New-Object System.IO.Pipes.NamedPipeClientStream(".", "LabelRescueRunnerJob", [System.IO.Pipes.PipeDirection]::InOut,
        [System.IO.Pipes.PipeOptions]::None, [System.Security.Principal.TokenImpersonationLevel]::Identification)
    $c.Connect(30000); $bw = New-Object IO.BinaryWriter($c); $bw.Write([int32]0x5842524C); $bw.Flush(); Start-Sleep 3; $c.Dispose()
    W "box pipe sent"
} catch { W "box error: $($_.Exception.Message)" }

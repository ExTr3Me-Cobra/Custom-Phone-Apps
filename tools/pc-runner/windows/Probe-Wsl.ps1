# Two-minute feasibility test for the PC runner, run once by the owner as administrator BEFORE the
# install. It changes nothing permanent: it makes a temporary account "LRProbe", tests what only
# this PC can answer, then removes the account, its profile, its task, its WSL box and its files.
#   1. WSL runs for a background account with no one logged in (S4U scheduled task).
#   2. ...with that account's profile folder admin-owned and a locked .wslconfig (networking off).
#   3. Inside that box only the loopback network exists.
#   4. The runner's pipe check identifies the other account (Identification-level token).
#   5. Every runner script parses (PowerShell syntax) at the given commit.
# Usage (Claude gives the exact line):
#   & ([scriptblock]::Create((irm <url of this file at a commit>))) -Commit <that commit>
param([Parameter(Mandatory = $true)][string]$Commit)
$ErrorActionPreference = "Stop"
if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Host "Run PowerShell as administrator." -ForegroundColor Red; return
}
if ($Commit -notmatch '^[0-9a-f]{40}$') { Write-Host "bad commit" -ForegroundColor Red; return }
$env:WSL_UTF8 = "1"
$D = "C:\ProgramData\LRProbe"
$Wsl = "C:\Program Files\WSL\wsl.exe"
$AlpineUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/x86_64/alpine-minirootfs-3.20.3-x86_64.tar.gz"
$AlpineSha = "D4E6FD67DCF75E40C451560AC7265166C2B72A0F38DDC9AAE756A7DE3D1EFA0C"
$report = New-Object Collections.Generic.List[string]
function R($m) { $report.Add($m); Write-Host $m }

Add-Type @"
using System; using System.Runtime.InteropServices;
public static class ProbePeer {
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool ImpersonateNamedPipeClient(IntPtr h);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool RevertToSelf();
  [DllImport("kernel32.dll")] static extern IntPtr GetCurrentThread();
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool OpenThreadToken(IntPtr t, uint a, bool self, out IntPtr tok);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool GetTokenInformation(IntPtr t, int cls, IntPtr buf, int len, out int got);
  [DllImport("advapi32.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool ConvertSidToStringSid(IntPtr sid, out string s);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  public static string ClientSid(IntPtr p) {
    IntPtr tok = IntPtr.Zero;
    if (!ImpersonateNamedPipeClient(p)) return "impersonate failed " + Marshal.GetLastWin32Error();
    try { if (!OpenThreadToken(GetCurrentThread(), 0x0008, true, out tok)) return "token failed " + Marshal.GetLastWin32Error(); }
    finally { RevertToSelf(); }
    IntPtr buf = Marshal.AllocHGlobal(256);
    try {
      int got; if (!GetTokenInformation(tok, 1, buf, 256, out got)) return "info failed " + Marshal.GetLastWin32Error();
      string s; return ConvertSidToStringSid(Marshal.ReadIntPtr(buf), out s) ? s : "sid failed";
    } finally { Marshal.FreeHGlobal(buf); CloseHandle(tok); }
  }
}
"@

function Cleanup {
    try { Stop-ScheduledTask -TaskName "LRProbe" -ErrorAction SilentlyContinue } catch {}
    try { Unregister-ScheduledTask -TaskName "LRProbe" -Confirm:$false -ErrorAction SilentlyContinue } catch {}
    $u = Get-LocalUser LRProbe -ErrorAction SilentlyContinue
    if ($u) {
        Get-CimInstance Win32_UserProfile | Where-Object SID -eq $u.SID.Value | ForEach-Object {
            if ($_.LocalPath) { takeown /f $_.LocalPath /r /d y /a *> $null; icacls $_.LocalPath /reset /t /c /q *> $null }
            Remove-CimInstance $_ -ErrorAction SilentlyContinue
        }
        Remove-LocalUser LRProbe
        $inf = "$env:TEMP\lrp.inf"; secedit /export /cfg $inf /areas USER_RIGHTS | Out-Null
        (Get-Content $inf) -replace (",?\*" + [regex]::Escape($u.SID.Value)), "" | Set-Content $inf -Encoding Unicode
        secedit /configure /db "$env:TEMP\lrp.sdb" /cfg $inf /areas USER_RIGHTS | Out-Null
        Remove-Item $inf, "$env:TEMP\lrp.sdb" -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path $D) { Remove-Item $D -Recurse -Force -ErrorAction SilentlyContinue }
}

try {
    R "Label Rescue PC runner probe, commit $Commit"
    R "Windows: $((Get-CimInstance Win32_OperatingSystem).Caption) $((Get-CimInstance Win32_OperatingSystem).BuildNumber)"
    $cs = Get-CimInstance Win32_ComputerSystem
    R "PC: $([Math]::Round($cs.TotalPhysicalMemory / 1GB)) GB memory, $($cs.NumberOfLogicalProcessors) logical processors"
    if (-not (Test-Path $Wsl)) { R "RESULT: WSL is not installed. Run 'wsl --install --no-distribution', restart, then run this test again."; return }
    R "WSL: $((& $Wsl --version | Select-String 'WSL' | Select-Object -First 1) -as [string])"
    R "Git: $(if (Test-Path 'C:\Program Files\Git\cmd\git.exe') { 'installed' } else { 'NOT installed (the installer will need it)' })"
    R "Hyper-V firewall for WSL: $(if (Get-Command Get-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue) { 'available' } else { 'NOT available' })"

    # 5. Syntax of every runner script at the commit.
    $base = "https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/$Commit/tools/pc-runner/windows"
    foreach ($f in "Install-Runner.ps1", "Helper.ps1", "BoxRun.ps1", "BoxReset.ps1", "Audit.ps1", "Update-Wsl.ps1", "get-installer.ps1") {
        $src = Invoke-RestMethod "$base/$f"; $tokens = $null; $errs = $null
        [void][Management.Automation.Language.Parser]::ParseInput($src, [ref]$tokens, [ref]$errs)
        R ("syntax ${f}: " + $(if ($errs.Count) { ($errs | ForEach-Object { "line $($_.Extent.StartLineNumber): $($_.Message)" }) -join "; " } else { "ok" }))
    }

    Cleanup
    New-Item -ItemType Directory -Force $D | Out-Null
    $ProgressPreference = "SilentlyContinue"
    Invoke-WebRequest -UseBasicParsing $AlpineUrl -OutFile "$D\alpine.tar.gz"
    if ((Get-FileHash "$D\alpine.tar.gz" -Algorithm SHA256).Hash -ne $AlpineSha) { R "RESULT: test image download didn't match its checksum."; return }

    # Temporary account (random password, never shown), allowed to run as a batch job.
    $b = New-Object byte[] 30; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
    New-LocalUser LRProbe -Password (ConvertTo-SecureString ([Convert]::ToBase64String($b) + "aA1!") -AsPlainText -Force) -Description "Label Rescue probe (temporary)" | Out-Null
    $sid = (Get-LocalUser LRProbe).SID.Value
    $inf = "$env:TEMP\lrp.inf"; secedit /export /cfg $inf /areas USER_RIGHTS | Out-Null
    $cfg = @(Get-Content $inf); $i = [Array]::FindIndex($cfg, [Predicate[string]]{ param($l) $l -match '^SeBatchLogonRight\s*=' })
    if ($i -ge 0) { $cfg[$i] += ",*$sid" } else { $cfg += "SeBatchLogonRight = *$sid" }
    $cfg | Set-Content $inf -Encoding Unicode; secedit /configure /db "$env:TEMP\lrp.sdb" /cfg $inf /areas USER_RIGHTS | Out-Null
    Remove-Item $inf, "$env:TEMP\lrp.sdb" -Force -ErrorAction SilentlyContinue

    # The account's script (admin-owned, read-only to it); it writes only out.txt.
    @'
$ErrorActionPreference = "Continue"; $env:WSL_UTF8 = "1"
$o = "C:\ProgramData\LRProbe\out.txt"; function W($m) { Add-Content $o $m }
$wsl = "C:\Program Files\WSL\wsl.exe"
if (-not (Test-Path "C:\ProgramData\LRProbe\phase2")) { W "phase1 profile=$env:USERPROFILE"; exit }
W "phase2 profile=$env:USERPROFILE"
$dir = Join-Path $env:LOCALAPPDATA "lrprobe"; New-Item -ItemType Directory -Force $dir | Out-Null
$r = & $wsl --import lrprobe $dir "C:\ProgramData\LRProbe\alpine.tar.gz" --version 2 2>&1; W "import exit=$LASTEXITCODE $($r -join ' ')"
$r = & $wsl -d lrprobe --exec /bin/sh -c 'echo RUN-OK; echo NET=$(ls /sys/class/net | grep -vx bonding_masters); id -u' 2>&1; W "run exit=$LASTEXITCODE $($r -join ' | ')"
$c = New-Object System.IO.Pipes.NamedPipeClientStream(".", "LRProbePipe", [IO.Pipes.PipeDirection]::InOut, [IO.Pipes.PipeOptions]::None, [Security.Principal.TokenImpersonationLevel]::Identification)
try { $c.Connect(15000); $w = New-Object IO.BinaryWriter($c); $w.Write([int32]0x5842524C); $w.Flush(); Start-Sleep 3; $c.Dispose(); W "pipe sent" } catch { W "pipe error $($_.Exception.Message)" }
& $wsl --unregister lrprobe 2>&1 | Out-Null; & $wsl --shutdown 2>&1 | Out-Null
W "end"
'@ | Set-Content "$D\inner.ps1" -Encoding ASCII
    Set-Content "$D\out.txt" "" -Encoding ASCII
    icacls $D /inheritance:r /grant:r "Administrators:(OI)(CI)F" "SYSTEM:(OI)(CI)F" "*${sid}:(OI)(CI)RX" | Out-Null
    icacls "$D\out.txt" /grant "*${sid}:(M)" | Out-Null

    $action = New-ScheduledTaskAction -Execute "C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$D\inner.ps1`""
    $principal = New-ScheduledTaskPrincipal -UserId "LRProbe" -LogonType S4U -RunLevel Limited
    $settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
    Register-ScheduledTask -TaskName "LRProbe" -Action $action -Principal $principal -Settings $settings -Force | Out-Null
    function Wait-Line($pat, $sec) { $end = (Get-Date).AddSeconds($sec); while ((Get-Date) -lt $end) { if ((Get-Content "$D\out.txt") -match $pat) { return $true }; Start-Sleep 2 }; $false }

    # 1. Phase 1: the background account runs at all, and gets a normal profile.
    Start-ScheduledTask -TaskName "LRProbe"
    if (-not (Wait-Line '^phase1' 120)) { R "RESULT: the background account's task didn't run (S4U)."; return }
    $prof = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $sid).LocalPath
    R "profile: $prof"
    if (-not $prof -or $prof -like "*TEMP*") { R "RESULT: the background account got no normal profile."; return }
    [void](Wait-Line 'zzz' 5)

    # 2. Lock the profile like the installer does, with networking off.
    "[wsl2]`nnetworkingMode=none`nguiApplications=false`nswap=0`n" | Set-Content "$prof\.wslconfig" -Encoding ASCII
    icacls "$prof\.wslconfig" /setowner Administrators | Out-Null
    icacls "$prof\.wslconfig" /inheritance:r /grant:r "Administrators:F" "SYSTEM:F" "*${sid}:R" | Out-Null
    icacls $prof /setowner Administrators | Out-Null
    icacls $prof /grant:r "Administrators:(OI)(CI)F" "SYSTEM:(OI)(CI)F" "*${sid}:(RX)" | Out-Null
    foreach ($sub in "AppData", "AppData\Local", "AppData\Local\Temp", "AppData\Local\lrprobe") {
        New-Item -ItemType Directory -Force "$prof\$sub" | Out-Null; icacls "$prof\$sub" /grant "*${sid}:(OI)(CI)M" | Out-Null
    }
    New-Item "$D\phase2" -ItemType File | Out-Null

    # 4. Pipe server (the helper's side), then phase 2.
    $sec = New-Object IO.Pipes.PipeSecurity
    $sec.AddAccessRule((New-Object IO.Pipes.PipeAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "Allow")))
    $sec.AddAccessRule((New-Object IO.Pipes.PipeAccessRule((New-Object Security.Principal.SecurityIdentifier $sid), "ReadWrite", "Allow")))
    $srv = New-Object IO.Pipes.NamedPipeServerStream("LRProbePipe", [IO.Pipes.PipeDirection]::InOut, 1, [IO.Pipes.PipeTransmissionMode]::Byte, [IO.Pipes.PipeOptions]::Asynchronous, 4096, 4096, $sec)
    $second = $true; try { (New-Object IO.Pipes.NamedPipeServerStream("LRProbePipe", [IO.Pipes.PipeDirection]::InOut, 1)).Dispose() } catch { $second = $false }
    R "pipe single instance: $(if ($second) { 'NO (a second copy was allowed)' } else { 'ok' })"
    Start-ScheduledTask -TaskName "LRProbe"
    $wait = $srv.WaitForConnectionAsync()
    if ($wait.Wait(240000)) {
        $br = New-Object IO.BinaryReader($srv)
        $hello = $br.ReadInt32()
        $got = [ProbePeer]::ClientSid($srv.SafePipeHandle.DangerousGetHandle())
        R "pipe client: $(if ($hello -eq 0x5842524C -and $got -eq $sid) { 'identified as the probe account (ok)' } else { "NOT identified ($got)" })"
    } else { R "pipe client: never connected" }
    $srv.Dispose()
    [void](Wait-Line '^end' 120)
    Get-Content "$D\out.txt" | Where-Object { $_ -match '\S' } | ForEach-Object { R "box: $_" }
    $out = Get-Content "$D\out.txt" -Raw
    $ok = ($out -match 'import exit=0') -and ($out -match 'RUN-OK') -and ($out -match 'NET=lo\s*\|') -and (-not $second) -and (($report -join "`n") -match 'identified as the probe account')
    R ("RESULT: " + $(if ($ok) { "PASS. The PC can host the runner." } else { "FAIL (see the lines above)." }))
} catch {
    R "RESULT: the test stopped: $($_.Exception.Message)"
} finally {
    Cleanup
    R "Cleanup done (temporary account, profile, task and files removed)."
    Write-Host ""
    Write-Host "Copy everything above (or take a screenshot) and send it to Claude." -ForegroundColor Cyan
}

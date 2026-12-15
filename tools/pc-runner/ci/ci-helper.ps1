# CI only: put in place of Helper.ps1 by ci-test.ps1 and started through the real \LabelRescue\Helper
# task, so it runs as LRHelper with the installer's ACLs. Does what Helper.ps1 relies on: reads the
# tokens, signs a commit like Publish (bare repo, commit-tree -S, Windows' ssh-keygen, the results key),
# serves the job pipe, starts BoxRun and Audit (task ACLs), and identifies BoxRun's account.
$ErrorActionPreference = "Continue"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$State = "C:\LabelRescueRunner"; $o = "$State\jobs\ci-helper.txt"
function W($m) { Add-Content $o $m }
function Lines { process { if ($_ -is [Management.Automation.ErrorRecord]) { $_.Exception.Message } else { "$_" } } }
Add-Type @"
using System; using System.Runtime.InteropServices;
public static class PipePeer {
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool ImpersonateNamedPipeClient(IntPtr h);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool RevertToSelf();
  [DllImport("kernel32.dll")] static extern IntPtr GetCurrentThread();
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool OpenThreadToken(IntPtr t, uint a, bool self, out IntPtr tok);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool GetTokenInformation(IntPtr t, int cls, IntPtr buf, int len, out int got);
  [DllImport("advapi32.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool ConvertSidToStringSid(IntPtr sid, out string s);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  // The client's user SID, read from its (identification-level) token; "" on any failure.
  public static string ClientSid(IntPtr p) {
    IntPtr tok = IntPtr.Zero;
    if (!ImpersonateNamedPipeClient(p)) return "";
    try { if (!OpenThreadToken(GetCurrentThread(), 0x0008, true, out tok)) return ""; }
    finally { RevertToSelf(); }
    IntPtr buf = Marshal.AllocHGlobal(256);
    try {
      int got; if (!GetTokenInformation(tok, 1, buf, 256, out got)) return "";
      string s; return ConvertSidToStringSid(Marshal.ReadIntPtr(buf), out s) ? s : "";
    } finally { Marshal.FreeHGlobal(buf); CloseHandle(tok); }
  }
}
"@
try {
    W "user=$env:USERNAME profile=$env:USERPROFILE"
    W "token_read=$([bool](Get-Content "$State\secrets\token_read" -ErrorAction SilentlyContinue)) token_results=$([bool](Get-Content "$State\secrets\token_results" -ErrorAction SilentlyContinue))"
    $g = "C:\Program Files\Git\cmd\git.exe"; $r = "$State\jobs\ci-repo"
    Remove-Item $r -Recurse -Force -ErrorAction SilentlyContinue
    & $g init -q --bare $r 2>&1 | Out-Null
    $env:GIT_INDEX_FILE = "$State\jobs\ci-index"
    $t = (& $g -C $r write-tree 2>&1 | Lines | Select-Object -Last 1)
    $out = @(& $g -C $r -c gpg.format=ssh -c gpg.ssh.program=C:/Windows/System32/OpenSSH/ssh-keygen.exe -c "user.signingkey=$State\secrets\results_ed25519" `
             -c "user.name=LabelRescue runner" -c user.email=runner@localhost commit-tree -S $t -m ci 2>&1 | Lines)
    Remove-Item Env:\GIT_INDEX_FILE
    $c = $out | Where-Object { $_ -match '^[0-9a-f]{40}$' } | Select-Object -Last 1
    W "sign $(if ($c -and ((& $g -C $r cat-file -p $c 2>$null) -match '^gpgsig ')) { 'ok' } else { 'FAILED ' + (($out | Where-Object { $_ }) -join ' / ') })"

    $boxSid = (Get-LocalUser LRBox).SID
    $sec = New-Object System.IO.Pipes.PipeSecurity
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "Allow")))
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule($boxSid, "ReadWrite", "Allow")))
    $srv = New-Object System.IO.Pipes.NamedPipeServerStream("LabelRescueRunnerJob", [System.IO.Pipes.PipeDirection]::InOut, 1,
        [System.IO.Pipes.PipeTransmissionMode]::Byte, [System.IO.Pipes.PipeOptions]::Asynchronous, 65536, 65536, $sec)
    try {
        try { Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxRun" -ErrorAction Stop; W "start BoxRun ok" } catch { W "start BoxRun FAILED $($_.Exception.Message)" }
        $w = $srv.WaitForConnectionAsync()
        if ($w.Wait(180000)) {
            $hello = (New-Object IO.BinaryReader($srv)).ReadInt32()
            $got = [PipePeer]::ClientSid($srv.SafePipeHandle.DangerousGetHandle())
            W "pipe $(if ($hello -eq 0x5842524C -and $got -eq $boxSid.Value) { 'identified LRBox' } else { "NOT identified hello=$hello sid=$got" })"
        } else { W "pipe: BoxRun never connected" }
    } finally { $srv.Dispose() }
    try { Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Audit" -ErrorAction Stop; W "start Audit ok" } catch { W "start Audit FAILED $($_.Exception.Message)" }
    # Recover (SYSTEM, DESIGN.md v12) in its harmless "check" mode: LRHelper may start it and read its answer.
    try {
        $rn = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
        "check" | Set-Content "$State\jobs\recover_mode.txt"; $rn | Set-Content "$State\jobs\recover_nonce.txt"
        Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Recover" -ErrorAction Stop
        $ra = @(); for ($k = 0; $k -lt 60; $k++) { Start-Sleep 2; $ra = @(Get-Content "C:\ProgramData\LabelRescueRunner\recover.txt" -ErrorAction SilentlyContinue); if ($ra -contains "NONCE $rn") { break } }
        W "recover check $(if ($ra -contains "NONCE $rn") { $ra[0] } else { 'no answer' })"
    } catch { W "recover check FAILED $($_.Exception.Message)" }
    # Not allowed: Helper (its own task) must not be changeable by LRHelper.
    try { Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "WslUpdate" -ErrorAction Stop | Out-Null; W "change WslUpdate ALLOWED (bad)" } catch { W "change WslUpdate refused (ok)" }
    # The live status publish, as this account (written by ci-test.ps1 from Helper.ps1's own functions).
    if (Test-Path "$State\jobs\status-test.ps1") {
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$State\jobs\status-test.ps1" 2>&1 | Lines | ForEach-Object { W "status: $_" }
    } else { W "status: no test script" }
} catch { W "helper error: $($_.Exception.Message)" }
W "done"

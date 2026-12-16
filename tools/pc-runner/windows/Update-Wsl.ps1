# Runs as SYSTEM weekly. Updates WSL (Microsoft-signed) and records the new
# expected version so the audit doesn't flag it.
$Flags = "C:\ProgramData\LabelRescueRunner"
$env:WSL_UTF8 = "1"
$Wsl = "C:\Program Files\WSL\wsl.exe"
# Dec 16 (audit W8): never while a box runs (the update restarts WSL under the job), and never without end.
try { if ((Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxRun" -ErrorAction Stop).State -eq "Running") { exit 0 } } catch { }
$p = Start-Process -FilePath $Wsl -ArgumentList @("--update") -NoNewWindow -PassThru
if (-not $p.WaitForExit(1800000)) { try { $p.Kill() } catch { }; exit 1 }
(& $Wsl --version | Select-String "WSL" | Select-Object -First 1) -as [string] | Set-Content "$Flags\wsl-version.txt"

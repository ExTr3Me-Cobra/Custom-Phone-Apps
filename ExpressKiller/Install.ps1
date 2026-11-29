$dir = Join-Path $env:LOCALAPPDATA 'ExpressKiller'; New-Item -ItemType Directory -Force $dir | Out-Null
Copy-Item (Join-Path $PSScriptRoot 'ExpressKiller.ps1') $dir -Force
$time = Read-Host 'Restart ExpressVPN every day at (24-hour time, Enter for 03:00)'; if (-not $time) { $time = '03:00' }
$a = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$dir\ExpressKiller.ps1`""
$t = New-ScheduledTaskTrigger -Daily -At $time
$s = New-ScheduledTaskSettingsSet -StartWhenAvailable -WakeToRun -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Minutes 10)
$p = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Highest
Register-ScheduledTask -TaskName 'Express Killer' -Action $a -Trigger $t -Settings $s -Principal $p -Force | Out-Null
Write-Host "Installed: ExpressVPN restarts every day at $time (also runs when you're next on, if the PC was off)."
Write-Host "Log: $dir\log.txt"
if ((Read-Host 'Run it once now to test? (y/n)') -eq 'y') { Start-ScheduledTask 'Express Killer'; Write-Host 'Started. Check the log in about 30 seconds.' }
Read-Host 'Press Enter to close'

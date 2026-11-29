# Portable: the task runs the script right here in this folder, and the log is kept here too.
$dir = $PSScriptRoot
$time = Read-Host 'Restart ExpressVPN every day at (24-hour time, Enter for 03:00)'; if (-not $time) { $time = '03:00' }
$a = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$dir\ExpressKiller.ps1`""
$t = New-ScheduledTaskTrigger -Daily -At $time
$s = New-ScheduledTaskSettingsSet -WakeToRun -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Minutes 10)
$p = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Highest
Register-ScheduledTask -TaskName 'Express Killer' -Action $a -Trigger $t -Settings $s -Principal $p -Force | Out-Null
Write-Host "Installed: ExpressVPN restarts every day at $time."
Write-Host "Log: $dir\log.txt"
Write-Host "If you move this folder, run Install.cmd again from its new spot."
# A "Test now" button (shortcut with the icon) in this folder.
$sh = New-Object -ComObject WScript.Shell
$l = $sh.CreateShortcut((Join-Path $dir 'Test now.lnk'))
$l.TargetPath = 'schtasks.exe'; $l.Arguments = '/Run /TN "Express Killer"'; $l.IconLocation = (Join-Path $dir 'ExpressKiller.ico'); $l.WorkingDirectory = $dir
$l.Description = 'Restart ExpressVPN now (Express Killer)'; $l.Save()
Write-Host "Made 'Test now' in this folder: double-click it to restart ExpressVPN right away."
if ((Read-Host 'Run it once now to test? (y/n)') -eq 'y') { Start-ScheduledTask 'Express Killer'; Write-Host 'Started. Check the log in about 30 seconds.' }
Read-Host 'Press Enter to close'

Add-Type -AssemblyName Microsoft.VisualBasic, PresentationFramework
function Say($m) { [System.Windows.MessageBox]::Show($m, 'Express Killer') | Out-Null }
# Portable: the task runs the script right here in this folder, and the log is kept here too.
$dir = $PSScriptRoot
$time = [Microsoft.VisualBasic.Interaction]::InputBox('Restart ExpressVPN every day at (24-hour time):', 'Express Killer', '03:00')
if (-not $time) { Say 'Cancelled. Nothing was installed.'; exit }
# If the folder has moved, the task can't find the script: it pops up a message saying to run Install.cmd again.
$script = Join-Path $dir 'ExpressKiller.ps1'
$check = "if (Test-Path -LiteralPath '$script') { & '$script' } else { Add-Type -AssemblyName PresentationFramework; " +
         "[System.Windows.MessageBox]::Show('Express Killer could not find its folder (it used to be at $dir). If you moved it, open the folder in its new spot and run Install.cmd again.', 'Express Killer', 'OK', 'Warning') | Out-Null }"
$enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($check))
$a = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -EncodedCommand $enc"
$t = New-ScheduledTaskTrigger -Daily -At $time
$s = New-ScheduledTaskSettingsSet -WakeToRun -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Minutes 10)
$p = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Highest
Register-ScheduledTask -TaskName 'Express Killer' -Action $a -Trigger $t -Settings $s -Principal $p -Force | Out-Null
$msg = "Installed: ExpressVPN restarts every day at $time.`n`nLog: $dir\log.txt`nIf you move this folder, run Install.cmd again from its new spot."
# The folder's own icon (desktop.ini + folder attributes). The path in desktop.ini is relative, so it moves with the folder.
$ini = Join-Path $dir 'desktop.ini'
"[.ShellClassInfo]`r`nIconResource=ExpressKiller.ico,0`r`n" | Set-Content -LiteralPath $ini -Encoding Unicode -Force
attrib +h +s "$ini"; attrib +r "$dir"
# A "Test now" button (shortcut with the icon) in this folder.
$sh = New-Object -ComObject WScript.Shell
$l = $sh.CreateShortcut((Join-Path $dir 'Test now.lnk'))
$l.TargetPath = 'schtasks.exe'; $l.Arguments = '/Run /TN "Express Killer"'; $l.IconLocation = 'shell32.dll,238'; $l.WorkingDirectory = $dir
$l.Description = 'Restart ExpressVPN now (Express Killer)'; $l.Save()
$msg += "`n`n'Test now' in this folder restarts ExpressVPN right away."
if ([System.Windows.MessageBox]::Show("$msg`n`nRun it once now to test?", 'Express Killer', 'YesNo') -eq 'Yes') {
  Start-ScheduledTask 'Express Killer'; Say 'Started. Check log.txt in about 30 seconds.' }

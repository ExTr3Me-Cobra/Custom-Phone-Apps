@echo off
powershell -NoProfile -Command "Start-Process powershell -Verb RunAs -ArgumentList '-NoProfile -Command Unregister-ScheduledTask -TaskName ''Express Killer'' -Confirm:$false; Write-Host Removed.; Read-Host ''Press Enter''' "

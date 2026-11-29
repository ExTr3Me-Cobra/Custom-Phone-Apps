@echo off
powershell -NoProfile -WindowStyle Hidden -Command "Start-Process powershell -Verb RunAs -WindowStyle Hidden -ArgumentList '-NoProfile -Command Unregister-ScheduledTask -TaskName ''Express Killer'' -Confirm:$false; Add-Type -AssemblyName PresentationFramework; [System.Windows.MessageBox]::Show(''Express Killer schedule removed.'',''Express Killer'')'"

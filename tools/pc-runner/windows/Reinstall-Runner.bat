@echo off
rem Reinstalls the PC runner at the pinned, tested commit (same line as OWNER-STEPS.md section 2).
rem Double-click it; it asks for admin, then for Key A and Key B.
net session >nul 2>&1 || (powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs" & exit /b)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$b=(New-Object Net.WebClient).DownloadData('https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/50dae7e049fa836ee4fdc65415f69e8a63fb1239/tools/pc-runner/windows/get-installer.ps1'); if((-join ([Security.Cryptography.SHA256]::Create().ComputeHash($b)|%%{$_.ToString('x2')})) -ne 'bb0d58202388d9f13d288b160dc674e71766bffe0d1689d46f38d769d51bd610'){throw 'mismatch'}; & ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b))) -Commit 50dae7e049fa836ee4fdc65415f69e8a63fb1239"
pause

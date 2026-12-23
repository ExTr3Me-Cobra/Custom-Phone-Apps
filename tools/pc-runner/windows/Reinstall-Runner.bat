@echo off
rem Reinstalls the PC runner at the pinned, tested commit (same line as OWNER-STEPS.md section 2).
rem Double-click it; it asks for admin, then for Key A and Key B.
net session >nul 2>&1 || (powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs" & exit /b)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$b=(New-Object Net.WebClient).DownloadData('https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/7064a5cfc059ceef8abdea796171a8461df6a103/tools/pc-runner/windows/get-installer.ps1'); if((-join ([Security.Cryptography.SHA256]::Create().ComputeHash($b)|%%{$_.ToString('x2')})) -ne 'aa7559caf9e00e574694b5e3929c732caded578206ec722b61042c90289bab3a'){throw 'mismatch'}; & ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b))) -Commit 7064a5cfc059ceef8abdea796171a8461df6a103"
pause

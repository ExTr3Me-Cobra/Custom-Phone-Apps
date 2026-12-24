@echo off
rem Reinstalls the PC runner at the pinned, tested commit (same line as OWNER-STEPS.md section 2).
rem Double-click it; it asks for admin, then for Key A and Key B.
net session >nul 2>&1 || (powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs" & exit /b)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$b=(New-Object Net.WebClient).DownloadData('https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/ebb42e7ac89b1344c886af4de11ec97618c43cef/tools/pc-runner/windows/get-installer.ps1'); if((-join ([Security.Cryptography.SHA256]::Create().ComputeHash($b)|%%{$_.ToString('x2')})) -ne '8aa00fbfd92d4caea5f3048de8166d06bcfc2c2e2bdebb49485650eadb1774d4'){throw 'mismatch'}; & ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b))) -Commit ebb42e7ac89b1344c886af4de11ec97618c43cef"
pause

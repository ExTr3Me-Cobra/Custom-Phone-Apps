@echo off
rem Reinstalls the PC runner at the pinned, tested commit (same line as OWNER-STEPS.md section 2).
rem Double-click it; it asks for admin, then for Key A and Key B.
net session >nul 2>&1 || (powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs" & exit /b)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$b=(New-Object Net.WebClient).DownloadData('https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/c5c53fff3bd546fc5425b7341aa3587d112d1426/tools/pc-runner/windows/get-installer.ps1'); if((-join ([Security.Cryptography.SHA256]::Create().ComputeHash($b)|%%{$_.ToString('x2')})) -ne '2755951d47067896ae1d6816f1c0085c3d547775e3ed5f7edd2f161236161256'){throw 'mismatch'}; & ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b))) -Commit c5c53fff3bd546fc5425b7341aa3587d112d1426"
pause

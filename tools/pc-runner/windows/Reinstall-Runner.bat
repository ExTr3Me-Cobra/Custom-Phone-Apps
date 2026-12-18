@echo off
rem Reinstalls the PC runner at the pinned, tested commit (same line as OWNER-STEPS.md section 2).
rem Double-click it; it asks for admin, then for Key A and Key B.
net session >nul 2>&1 || (powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs" & exit /b)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$b=(New-Object Net.WebClient).DownloadData('https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/0a34df45d4411271ce1ee6290c6745ce800af2b2/tools/pc-runner/windows/get-installer.ps1'); if((-join ([Security.Cryptography.SHA256]::Create().ComputeHash($b)|%%{$_.ToString('x2')})) -ne 'c144fa64901a5c2b5a9c9ff54f0a3bb5894988c4f1986c27aec770d13f9050b5'){throw 'mismatch'}; & ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b))) -Commit 0a34df45d4411271ce1ee6290c6745ce800af2b2"
pause

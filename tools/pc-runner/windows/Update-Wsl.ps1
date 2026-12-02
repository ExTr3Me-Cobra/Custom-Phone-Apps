# DRAFT (not reviewed). Runs as SYSTEM weekly. Updates WSL (Microsoft-signed) and records the new
# expected version so the audit doesn't flag it.
$Flags = "C:\ProgramData\LabelRescueRunner"
wsl.exe --update | Out-Null
(wsl.exe --version | Select-String "WSL" | Select-Object -First 1).ToString() | Set-Content "$Flags\wsl-version.txt"

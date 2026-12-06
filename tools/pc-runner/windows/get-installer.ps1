# Bootstrap for the owner's install line (OWNER-STEPS.md). The line itself downloads THIS file from
# a fixed commit and checks its SHA-256 before running it. This file then downloads each runner
# file from the same commit into memory, checks it against the SHA-256 pinned below, and writes it
# straight into the admin-only install folder (never a user-writable temp folder), then starts the
# installer there with the reviewed commit. Any mismatch stops before anything is installed.
$ErrorActionPreference = "Stop"
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }   # module commands (tasks, firewall) ignore the line above
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"   # Windows' own modules only
if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Run PowerShell as administrator."
}
$Commit = "1f189342de5dfee39be2cc06c892be7e3123c212"
$Files = [ordered]@{
    "Install-Runner.ps1" = "68364a4e75147efdaa9593ec3f4559dfdb02043e3ef2b2332367f7341365df3a"
    "Helper.ps1"         = "ceefb0b747f63c054d12a4bd1101d747c8ddd915432884c95b3af930f86cdcbb"
    "BoxRun.ps1"         = "e09dfadf47cca17295d9320b44d47e269e8a69dc3ff8d30505f34888926e7fc9"
    "BoxReset.ps1"       = "a9097d460e8d2b20a293a5dcbba4a995107ff48734b179f2f83b5a8330a747d9"
    "Audit.ps1"          = "038c1211f3223b054e48372dda07d0701f1b67225b81c53decafbeea426188fb"
    "Update-Wsl.ps1"     = "145e5f288c8edd68c364e6b54be8a39035f66f108c81cefaadeae7c7a6a68154"
    "askpass.sh"         = "f499ab7b949ec416b7fb09a1b4741aaab0160f4366c2d2337292049da8b26073"
    "Dashboard.ps1"      = ""
}
if ($Commit -notmatch '^[0-9a-f]{40}$') { throw "This installer hasn't been reviewed yet (no pinned commit)." }
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$wc = New-Object Net.WebClient
$sha = [Security.Cryptography.SHA256]::Create()
$got = @{}
foreach ($name in $Files.Keys) {
    $b = $wc.DownloadData("https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/$Commit/tools/pc-runner/windows/$name")
    $h = -join ($sha.ComputeHash($b) | ForEach-Object { $_.ToString("x2") })
    if ($h -ne $Files[$name].ToLower()) { throw "$name doesn't match the reviewed version. Nothing was installed." }
    $got[$name] = $b
}
# Program Files: only administrators can create folders there. Lock it before writing anything.
$Install = "C:\Program Files\LabelRescueRunner"
New-Item -ItemType Directory -Force $Install | Out-Null
icacls $Install /setowner "*S-1-5-32-544" | Out-Null
icacls $Install /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" | Out-Null
foreach ($name in $Files.Keys) { [IO.File]::WriteAllBytes((Join-Path $Install $name), $got[$name]) }
Write-Host "All files match the reviewed version ($Commit)."
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Install "Install-Runner.ps1") -Commit $Commit

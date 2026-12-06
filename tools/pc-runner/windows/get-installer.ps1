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
$Commit = "15dbd5b03ae35561b730656239b6e0c4320a553d"
$Files = [ordered]@{
    "Install-Runner.ps1" = "27b17d48f662e7e98bed23222c9c35a4330874ebe1af7551015dae65910de6bd"
    "Helper.ps1"         = "5313a78be45a073ce9599b1e7717ea06bb1601865b38f20e9717956c0aeea5da"
    "BoxRun.ps1"         = "0b67e1608ba9e1a344e90f70937db69ceabbdddd14634b591d9ec5f135059455"
    "BoxReset.ps1"       = "c75227e579d26223eed9cffcf1950eafdeb653be7cec0ea70441ade0a52d9e51"
    "Audit.ps1"          = "90c171c21998108cf4be55a53247c90535742f3024e38f52bc22038c5444ffdf"
    "Update-Wsl.ps1"     = "145e5f288c8edd68c364e6b54be8a39035f66f108c81cefaadeae7c7a6a68154"
    "askpass.sh"         = "f499ab7b949ec416b7fb09a1b4741aaab0160f4366c2d2337292049da8b26073"
    "Dashboard.ps1"      = "e1dc87c511356263016172851ec8b88acbda06d5dcc88f0ec9cfa366000c8e18"
}
if ($Commit -notmatch '^[0-9a-f]{40}$') { throw "This installer hasn't been reviewed yet (no pinned commit)." }
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$wc = New-Object Net.WebClient
$sha = [Security.Cryptography.SHA256]::Create()
$got = @{}
$i = 0
foreach ($name in $Files.Keys) {
    Write-Progress -Activity "Getting the reviewed runner files" -Status "$name ($($i + 1) of $($Files.Count))" -PercentComplete (100 * $i / $Files.Count); $i++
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
Write-Progress -Activity "Getting the reviewed runner files" -Completed
Write-Host "All files match the reviewed version ($Commit)."
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Install "Install-Runner.ps1") -Commit $Commit

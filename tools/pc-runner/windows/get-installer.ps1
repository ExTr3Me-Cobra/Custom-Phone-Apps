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
$Commit = "9ac3159505709d4ba1377039bf91feb7d40da3a1"
$Files = [ordered]@{
    "Install-Runner.ps1" = "7892bc37cae0c4ffc4db70cd7cd9ca0dc901eab797c069f75d478bf68e77a0a3"
    "Helper.ps1"         = "fd581cb990a310991309325d8fd1c0c6df769baae6e7ba7a06302c90d783fd46"
    "BoxRun.ps1"         = "2da0c1513be4b2b17426917268cd38ba2efcfdb60c7a11c8c7b6b8758ba5d592"
    "BoxReset.ps1"       = "7895d919274a5757dd9957ac71eb8ff39255a2b8004f830746537bf3e6d43e3b"
    "Audit.ps1"          = "6a1f61b536d16d5c0cb001b6a604fb06da2f803cc70b0bca1b42a7bef3c5d1a6"
    "Update-Wsl.ps1"     = "145e5f288c8edd68c364e6b54be8a39035f66f108c81cefaadeae7c7a6a68154"
    "askpass.sh"         = "f499ab7b949ec416b7fb09a1b4741aaab0160f4366c2d2337292049da8b26073"
    "Dashboard.ps1"      = "963c326bbf06243430d5ffa272698b64a13a27145133447f1027b5791156e27f"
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

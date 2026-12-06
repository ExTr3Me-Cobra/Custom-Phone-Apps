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
$Commit = "4355f0b8757a08960d2fe3dbc4f8acb3f491bb10"
$Files = [ordered]@{
    "Install-Runner.ps1" = "7f538d9aaa11aee2d07f7a0c3448bd889a41ef7c9f13146b5c80620c750df55b"
    "Helper.ps1"         = "e3add35df1c302e6671546a0eac87427996f472b8458996b211e6b693f436b1b"
    "BoxRun.ps1"         = "d1ce9e4f31732a52b4a5c4e4259274e680a69b597f0f82cf7546448e8cc62097"
    "BoxReset.ps1"       = "c75227e579d26223eed9cffcf1950eafdeb653be7cec0ea70441ade0a52d9e51"
    "Audit.ps1"          = "90c171c21998108cf4be55a53247c90535742f3024e38f52bc22038c5444ffdf"
    "Update-Wsl.ps1"     = "145e5f288c8edd68c364e6b54be8a39035f66f108c81cefaadeae7c7a6a68154"
    "askpass.sh"         = "f499ab7b949ec416b7fb09a1b4741aaab0160f4366c2d2337292049da8b26073"
    "Dashboard.ps1"      = "b760afc88b650de1a345a579b62fd10ce00ea9fec3e265dd281d4df89a8fe161"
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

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
$Commit = "856714be8b81e3f6c6c975147c2df9274a8dbc4e"
$Files = [ordered]@{
    "Install-Runner.ps1" = "c2a9b2d9d16c7807feaa353a7a72826a3cbebf4a8b17c97d3b4cc49202343dc2"
    "Helper.ps1"         = "da9577530d55b95df16a6122d4b06e3ba740bce9157f986093e145694bc438d9"
    "BoxRun.ps1"         = "b77029da41c5d06e3346ecb9740991d5c8cf9807bd8f195fcd36e95bbb1b3e5d"
    "BoxReset.ps1"       = "c2322b88b21c00b337f62f2aaa1fd30601cc077d98308e480445ceffc1e10f92"
    "Audit.ps1"          = "f2092363ffaadc02c8a3986680cf7a3815d9eefe5c93fdb10f5f2d85d724745a"
    "Recover.ps1"        = "c98d8ae3d31d088c97144b40fcc19d6a1c3f7f0081cb9354ca89536c1c82606a"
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

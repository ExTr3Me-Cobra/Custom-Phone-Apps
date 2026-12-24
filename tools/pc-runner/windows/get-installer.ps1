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
$Commit = "eadb2d4714d4e56fe8df31162881b14308c423f5"
$Files = [ordered]@{
    "Install-Runner.ps1" = "f6fa6624ece63d0a224e75eb3971724034a9474f5eaca54b7498e42917b0703e"
    "Helper.ps1"         = "29a85646b58b194866eb7ef4ecbf23c790c8bcb8f5d097310c1411edc6b279b7"
    "BoxRun.ps1"         = "47025bd202c03d02e9bbe71931a03274d596dce9caadd7805b9af926bc39ee8e"
    "BoxReset.ps1"       = "c2322b88b21c00b337f62f2aaa1fd30601cc077d98308e480445ceffc1e10f92"
    "Audit.ps1"          = "871f3f7cbb6ea6cbbb7f62481a9acf39bf568ad1bdbf28907adba1821a07dbda"
    "Recover.ps1"        = "3c3524931e98d2159e052d826e799149a05ff45bb6f69d5d4997f52072b1231a"
    "Update-Wsl.ps1"     = "5ed7a7db87e9f4a5f082006bfba397870d605c0f4fee687ead823a433358b63d"
    "askpass.sh"         = "f499ab7b949ec416b7fb09a1b4741aaab0160f4366c2d2337292049da8b26073"
    "Dashboard.ps1"      = "ae83a955ee317a6df4c426532f14787a84b038fcf8c1bc28fb226d080634f152"
    "LabelRescue.ico"    = "e7832a235a7c091df4b5434e61b557fbecd2745f22c101bc9cb52c1df16f1239"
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
# Stop the runner's tasks before any file is replaced, so no task runs a mix of old and new files
# (the installer below disables and stops them again, then turns them back on when it finishes).
foreach ($t in "Helper", "BoxRun", "Audit", "Recover") {
    try { Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction Stop | Out-Null } catch { }
    try { Stop-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction Stop } catch { }
}
try { Stop-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset" -ErrorAction Stop } catch { }   # stopped, not disabled (as the installer does)
foreach ($name in $Files.Keys) { [IO.File]::WriteAllBytes((Join-Path $Install $name), $got[$name]) }
Write-Progress -Activity "Getting the reviewed runner files" -Completed
Write-Host "All files match the reviewed version ($Commit)."
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Install "Install-Runner.ps1") -Commit $Commit

# DRAFT (not reviewed). Bootstrap for the owner's one-line install command (OWNER-STEPS.md):
# downloads the runner scripts from the REVIEWED commit, checks every file's SHA-256 against the
# values pinned below (filled in at review time), and only then runs Install-Runner.ps1 as admin.
# Any mismatch stops before anything is installed.
#Requires -RunAsAdministrator
$ErrorActionPreference = "Stop"
$Commit = "REPLACE_WITH_REVIEWED_COMMIT_SHA"
$Files = [ordered]@{
    "Install-Runner.ps1" = "REPLACE"
    "Helper.ps1"         = "REPLACE"
    "BoxRun.ps1"         = "REPLACE"
    "BoxReset.ps1"       = "REPLACE"
    "Audit.ps1"          = "REPLACE"
    "Update-Wsl.ps1"     = "REPLACE"
    "askpass.cmd"        = "REPLACE"
}
if ($Commit -notmatch '^[0-9a-f]{40}$') { throw "This installer hasn't been reviewed yet (no pinned commit)." }
$dir = Join-Path $env:TEMP "LabelRescueRunner-install"
New-Item -ItemType Directory -Force $dir | Out-Null
foreach ($name in $Files.Keys) {
    $url = "https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/$Commit/tools/pc-runner/windows/$name"
    Invoke-WebRequest -UseBasicParsing $url -OutFile (Join-Path $dir $name)
    $got = (Get-FileHash (Join-Path $dir $name) -Algorithm SHA256).Hash
    if ($got -ne $Files[$name].ToUpper()) { throw "$name doesn't match the reviewed version. Nothing was installed." }
}
Write-Host "All files match the reviewed version ($Commit)."
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $dir "Install-Runner.ps1")

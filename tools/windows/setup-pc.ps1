# Label Rescue: sets up this Windows PC to run the app's desktop tests for Claude.
# Run in PowerShell:  powershell -ExecutionPolicy Bypass -File setup-pc.ps1
# Installs Git, Java 17, Python 3.12 and the Claude app (skips what's already there), copies the
# project to C:\LabelRescue, downloads the text reader the tests use, and runs a quick test.

$ErrorActionPreference = "Stop"
$Folder = "C:\LabelRescue"

function Install($id, $name) {
    Write-Host "== $name"
    winget install -e --id $id --accept-package-agreements --accept-source-agreements --silent
    if ($LASTEXITCODE -ne 0 -and $LASTEXITCODE -ne -1978335189) { Write-Host "   (winget said $LASTEXITCODE; already installed is fine)" }
}

Install "Git.Git" "Git"
Install "EclipseAdoptium.Temurin.17.JDK" "Java 17"
Install "Python.Python.3.12" "Python 3.12"
Install "Anthropic.Claude" "Claude app"

# Pick up the new programs without reopening PowerShell.
$env:Path = [Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [Environment]::GetEnvironmentVariable("Path", "User")
$jdk = Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($jdk) { $env:JAVA_HOME = $jdk.FullName; [Environment]::SetEnvironmentVariable("JAVA_HOME", $jdk.FullName, "User") }

Write-Host "== Project in $Folder"
if (Test-Path "$Folder\.git") {
    git -C $Folder fetch origin claude/label-rescue-app
    git -C $Folder checkout claude/label-rescue-app
    git -C $Folder pull --ff-only
} else {
    # A GitHub sign-in window may open the first time: sign in with the account that has the repo.
    git clone -b claude/label-rescue-app https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps.git $Folder
}

Write-Host "== Text reader for the tests"
py -3.12 -m pip install --quiet onnxruntime onnx
py -3.12 "$Folder\training\fetch_test_models.py"

Write-Host "== Quick test (the first run downloads Gradle, a few minutes)"
Push-Location $Folder
.\gradlew.bat :core:test --console=plain
Pop-Location

Write-Host ""
Write-Host "All set. Last step: open the Claude app, Settings > Claude Code > Remote Control,"
Write-Host "add the folder $Folder, and keep the app running. Then tell Claude it's ready."

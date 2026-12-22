# Medusa AI Studio - one-line installer / updater.
# Run in PowerShell:
#   [Net.ServicePointManager]::SecurityProtocol='Tls12'; irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/medusa-ai-studio-app/downloads/get.ps1 | iex
# It downloads the latest ZIP (no browser, so Windows does not mark it as blocked), checks its
# SHA-256 against the published value, extracts it to a temporary folder and runs INSTALL.bat.
# The installer then deletes the temporary files itself. ASCII only on purpose.
& {
    $ErrorActionPreference = 'Stop'
    $ProgressPreference = 'SilentlyContinue'
    try { [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12 } catch {}
    $base = 'https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/medusa-ai-studio-app/downloads'
    # Second address for the same files (GitHub's API host), used when the first cannot be reached.
    $api = 'https://api.github.com/repos/ExTr3Me-Cobra/Custom-Phone-Apps/contents/downloads'
    $ref = 'claude/medusa-ai-studio-app'
    function Get-MedusaFile([string]$file, [string]$out) {
        try {
            if ($out) { Invoke-WebRequest -UseBasicParsing -Uri "$base/$file" -OutFile $out -Headers @{ 'Cache-Control' = 'no-cache' }; return }
            return (Invoke-RestMethod -UseBasicParsing -Uri "$base/$file" -Headers @{ 'Cache-Control' = 'no-cache' })
        } catch {
            Write-Host '  (first download address did not answer, trying the second)' -ForegroundColor DarkGray
            $h = @{ Accept = 'application/vnd.github.raw'; 'User-Agent' = 'medusa-installer' }
            if ($out) { Invoke-WebRequest -UseBasicParsing -Uri "$api/${file}?ref=$ref" -OutFile $out -Headers $h; return }
            return (Invoke-RestMethod -UseBasicParsing -Uri "$api/${file}?ref=$ref" -Headers $h)
        }
    }
    try {
        Write-Host 'Checking for the latest Medusa AI Studio...' -ForegroundColor Cyan
        $latest = ([string](Get-MedusaFile 'LATEST.txt' '')).Trim() -split '\s+'
        $name = $latest[0]; $want = $latest[1].ToLower()
        if ($name -notmatch '^Medusa_AI_Studio_v[0-9.]+_Windows\.zip$' -or $want -notmatch '^[0-9a-f]{64}$') { throw 'The version information looks wrong.' }
        $work = Join-Path $env:TEMP 'MedusaAIStudio-Setup'
        if (Test-Path -LiteralPath $work) { Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue }
        New-Item -ItemType Directory -Path $work -Force | Out-Null
        $zip = Join-Path $work $name
        Write-Host "Downloading $name ..." -ForegroundColor Cyan
        Get-MedusaFile $name $zip
        $got = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLower()
        if ($got -ne $want) { throw 'The download did not match its published checksum (it may have just been updated). Wait a few minutes and run the command again.' }
        $dest = Join-Path $work ($name -replace '\.zip$', '')
        Expand-Archive -LiteralPath $zip -DestinationPath $dest -Force
        try { Get-ChildItem -LiteralPath $dest -Recurse -File | Unblock-File -ErrorAction SilentlyContinue } catch {}
        $bat = Join-Path $dest 'MedusaAIStudio\INSTALL.bat'
        if (-not (Test-Path -LiteralPath $bat)) { throw 'The download did not have the expected layout.' }
        Write-Host 'Download verified. Starting the installer...' -ForegroundColor Green
        Push-Location $env:TEMP
        try { & cmd.exe /c "`"$bat`"" } finally { Pop-Location }
    } catch {
        Write-Host "Could not install Medusa AI Studio: $($_.Exception.Message)" -ForegroundColor Red
    }
}

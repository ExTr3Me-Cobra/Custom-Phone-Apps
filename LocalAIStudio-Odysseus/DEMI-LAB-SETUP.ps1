# Medusa AI Studio - Demi Lab setup (one time).
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
#
# Demi Lab lets Claude send test messages to Demi and read her replies, so Claude can tune how
# she answers, while you watch every message in a window. Nothing connects to this PC:
#   - Claude leaves test rounds (text only) in a PRIVATE GitHub repository of yours.
#   - Demi Lab, on this PC, picks them up, asks the AI model, and posts her replies back there.
# During a test Demi has no tools: she cannot read your files, her memory of you, your chats or the web.
# Demi Lab runs only after you start it, and until you quit it from its tray icon.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$labDir = Join-Path $Root 'data\demi-lab'

Write-Host ''
Write-Host '  MEDUSA AI STUDIO - DEMI LAB SETUP' -ForegroundColor Green
Write-Host ''
if (-not (Test-Path -LiteralPath (Join-Path $Root 'install.json'))) {
    Write-Host '  Medusa AI Studio is not installed in this folder. Install it first, then run' -ForegroundColor Yellow
    Write-Host '  DEMI-LAB-SETUP.bat from the Medusa AI Studio folder (not from the download).' -ForegroundColor Yellow
    Read-Host '  Press Enter to close'; exit 1
}
Write-Host '  You need two things from GitHub (Claude gives you the steps):'
Write-Host '    1. A PRIVATE repository, for example medusa-demi-lab.'
Write-Host '    2. A key (fine-grained token) that can reach ONLY that repository,'
Write-Host '       with "Contents: Read and write".'
Write-Host ''

[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$default = 'ExTr3Me-Cobra/medusa-demi-lab'
while ($true) {
    $repo = Read-Host "  Repository (owner/name) [$default]"
    if (-not $repo) { $repo = $default }
    $repo = $repo.Trim() -replace '^https://github\.com/', '' -replace '\.git$', ''
    if ($repo -notmatch '^[A-Za-z0-9_.-]{1,60}/[A-Za-z0-9_.-]{1,100}$') { Write-Host '  That does not look like owner/name. Try again.' -ForegroundColor Yellow; continue }

    $secure = Read-Host '  Paste the key (it stays hidden) and press Enter' -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $token = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr).Trim() } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
    if (-not $token) { Write-Host '  No key entered. Try again.' -ForegroundColor Yellow; continue }

    Write-Host '  Checking with GitHub...'
    $headers = @{ Authorization = "Bearer $token"; Accept = 'application/vnd.github+json'; 'X-GitHub-Api-Version' = '2022-11-28'; 'User-Agent' = 'demi-lab' }
    $problem = $null
    try {
        $info = Invoke-RestMethod -Uri "https://api.github.com/repos/$repo" -Headers $headers -TimeoutSec 30
        if ($info.private -ne $true) { $problem = 'That repository is PUBLIC. Demi Lab only works with a private one. Make it private (or create a new private one) and try again.' }
        elseif (-not $info.permissions.push) { $problem = 'The key can see the repository but cannot write to it. Give it "Contents: Read and write".' }
    } catch {
        $code = 0; try { $code = [int]$_.Exception.Response.StatusCode } catch {}
        if ($code -eq 401) { $problem = 'GitHub did not accept the key. Copy it again (it starts with github_pat_).' }
        elseif ($code -eq 404) { $problem = 'GitHub cannot find that repository with this key. Check the name, and that the key was given access to it.' }
        else { $problem = "Could not reach GitHub ($($_.Exception.Message))." }
    }
    if ($problem) { Write-Host "  $problem" -ForegroundColor Yellow; Write-Host ''; continue }
    break
}

# The key is stored encrypted for your Windows account only (Windows data protection).
New-Item -ItemType Directory -Force -Path $labDir | Out-Null
$enc = ConvertTo-SecureString -String $token -AsPlainText -Force | ConvertFrom-SecureString
Set-Content -LiteralPath (Join-Path $labDir 'key.dat') -Value $enc -Encoding ASCII
(@{ repo = $repo } | ConvertTo-Json) | Set-Content -LiteralPath (Join-Path $labDir 'config.json') -Encoding ASCII
$token = $null

Write-Host ''
Write-Host '  Done. Demi Lab is set up.' -ForegroundColor Green
Write-Host '  To use it: open "Demi Lab" from the desktop or Start menu, then tell Claude it is running.'
Write-Host '  Closing its window hides it in the system tray (by the clock). Right-click that icon to quit.'
Write-Host '  To turn it off for good: delete the key on GitHub, or delete the folder'
Write-Host "    $labDir"
Write-Host ''
$go = Read-Host '  Start Demi Lab now? (Y/N)'
if ($go -match '^[Yy]') { Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File', "`"$(Join-Path $Root 'DEMI-LAB.ps1')`"") | Out-Null }

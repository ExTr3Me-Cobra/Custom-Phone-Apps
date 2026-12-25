# Viper Vision Finder (Windows): lists everything Viper Vision left on a phone plugged in by USB.
# Nothing is deleted unless you pick it from the list and confirm. See README.md.

& {
    $ErrorActionPreference = 'Continue'
    $ProgressPreference = 'SilentlyContinue'
    try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }
    $knownPackages = @('com.vipervision.app', 'com.vipervision.app.debug')
    $namePattern = 'viper[ ._-]?vision'

    function Get-Adb {
        $found = Get-Command adb -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found) { return $found.Source }
        $dir = Join-Path $env:LOCALAPPDATA 'ViperVisionFinder'
        $exe = Join-Path $dir 'platform-tools\adb.exe'
        if (Test-Path $exe) { return $exe }
        Write-Host "Downloading Google's phone tools (one time)..."
        New-Item -ItemType Directory -Force $dir | Out-Null
        $zip = Join-Path $dir 'platform-tools.zip'
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        Invoke-WebRequest -UseBasicParsing 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile $zip -ErrorAction Stop
        Expand-Archive $zip $dir -Force -ErrorAction Stop
        Remove-Item $zip
        return $exe
    }

    # Runs a command on the phone. Only single quotes may be used inside it.
    function Invoke-Phone([string]$command) {
        @(& $adb -s $serial shell -n $command 2>&1 | ForEach-Object { "$_".TrimEnd() })
    }

    function Get-AppRecord([string]$package) {
        $dump = Invoke-Phone "dumpsys package $package"
        $inside = $false; $version = ''; $users = @()
        foreach ($line in $dump) {
            if ($line -match '^  Package \[(.+?)\]') { $inside = $Matches[1] -eq $package; if ($inside) { $exists = $true }; continue }
            if ($line -match '^\S') { $inside = $false }
            if (-not $inside) { continue }
            if ($line -match 'versionCode=(\d+)') { $version = $Matches[1] }
            if ($line -match '^\s+User (\d+):.*\binstalled=(true|false)') {
                $id = $Matches[1]; $installed = $Matches[2] -eq 'true'
                # Android still says "installed=true" for data kept after uninstalling, but then there's no APK.
                if ($installed) { $installed = (Invoke-Phone "pm path --user $id $package") -match 'package:|Exception|permission' }
                $users += [pscustomobject]@{ Id = $id; Installed = [bool]$installed }
            }
        }
        if ($exists) { [pscustomobject]@{ Package = $package; Version = $version; Users = $users } }
    }

    function Find-Leftovers {
        $packages = $knownPackages + @(Invoke-Phone 'pm list packages -u' |
            ForEach-Object { $_ -replace '^package:', '' } | Where-Object { $_ -match "^[\w.]+$" -and $_ -match $namePattern })
        foreach ($package in ($packages | Select-Object -Unique)) {
            $record = Get-AppRecord $package
            if (-not $record) { continue }
            $on = @($record.Users | Where-Object Installed | ForEach-Object Id)
            if ($on.Count) {
                $what = "INSTALLED APP and its data (phone user $($on -join ', '))"
                if ($on -notcontains '0') { $what += ' - not the main user: Secure Folder, work profile or second user' }
            } else { $what = 'HIDDEN APP DATA kept after uninstalling (models, settings). Blocks a new install' }
            [pscustomobject]@{ Kind = 'app'; Target = $package; What = $what; Detail = "$package, build $($record.Version)"; Users = $record.Users }
        }
        $lines = Invoke-Phone "for d in /sdcard/ /storage/????-????/; do [ -d `$d ] && find `$d -iname '*viper*vision*' -prune -exec du -sk {} \; 2>/dev/null; done"
        foreach ($line in $lines) {
            if ($line -notmatch '^(\d+)\s+(/(?:sdcard|storage)/.+)$') { continue }
            $kb = [long]$Matches[1]; $path = $Matches[2] -replace '//+', '/'
            if (($path -split '/')[-1] -notmatch $namePattern) { continue }
            $what = 'File or folder'
            if ($path -match '\.apk$') { $what = 'Downloaded installer' }
            elseif ($path -match '/Android/(data|media|obb)/') { $what = 'App folder' }
            elseif ($path -match '/(Pictures|Movies|DCIM)/') { $what = 'PHOTOS/VIDEOS saved from Viper Vision - may be the only copies' }
            [pscustomobject]@{ Kind = 'path'; Target = $path; What = $what; Detail = "$path  ($([math]::Round($kb / 1024, 1)) MB)"; Users = @() }
        }
    }

    function Remove-Leftover($item) {
        if ($item.Kind -eq 'app') {
            $output = @(& $adb -s $serial uninstall $item.Target 2>&1 | ForEach-Object { "$_" })
            if (Get-AppRecord $item.Target) {
                foreach ($user in $item.Users) { $output += Invoke-Phone "pm uninstall --user $($user.Id) $($item.Target)" }
            }
            $gone = -not (Get-AppRecord $item.Target)
        } else {
            $quoted = "'" + $item.Target.Replace("'", "'\''") + "'"
            $output = Invoke-Phone "rm -rf $quoted"
            $gone = (Invoke-Phone "[ -e $quoted ] && echo there || echo gone") -contains 'gone'
        }
        if ($gone) { Write-Host 'Deleted.' -ForegroundColor Green }
        else {
            Write-Host 'The phone did not delete it. It said:' -ForegroundColor Red
            $output | ForEach-Object { Write-Host "  $_" }
        }
    }

    try { $adb = Get-Adb } catch { Write-Host "Couldn't download the phone tools: $_" -ForegroundColor Red; return }
    & $adb start-server 2>&1 | Out-Null

    while ($true) {
        $devices = @(& $adb devices 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match '^\S+\t\w+' })
        $ready = @($devices | Where-Object { $_ -match '\tdevice$' })
        if ($ready.Count -eq 1 -and $devices.Count -eq 1) { $serial = ($ready[0] -split '\t')[0]; break }
        if ($devices.Count -gt 1) { Write-Host 'More than one phone is connected. Leave only the one to check.' -ForegroundColor Yellow }
        elseif ($devices -match 'unauthorized') { Write-Host 'Unlock the phone and tap Allow on the USB debugging message.' -ForegroundColor Yellow }
        else { Write-Host 'No phone found. Plug it in, unlock it, and turn on USB debugging in Developer options.' -ForegroundColor Yellow }
        if ((Read-Host 'Press Enter to try again, or type Q to quit') -eq 'q') { return }
    }
    Write-Host "Phone: $(Invoke-Phone 'getprop ro.product.manufacturer') $(Invoke-Phone 'getprop ro.product.model')" -ForegroundColor Cyan

    while ($true) {
        Write-Host "`nLooking for Viper Vision leftovers..."
        $items = @(Find-Leftovers)
        if ((Invoke-Phone 'echo connected') -notcontains 'connected') { Write-Host 'Lost the phone. Plug it back in and run this again.' -ForegroundColor Red; return }
        if (-not $items.Count) { Write-Host 'Nothing found.' -ForegroundColor Green; return }
        for ($i = 0; $i -lt $items.Count; $i++) {
            Write-Host "`n[$($i + 1)] $($items[$i].What)" -ForegroundColor Yellow
            Write-Host "    $($items[$i].Detail)"
        }
        $answer = "$(Read-Host "`nType a number to delete that one, or Q to quit")".Trim()
        if ($answer -eq 'q' -or $answer -eq '') { return }
        if ($answer -notmatch '^\d{1,4}$' -or [int]$answer -lt 1 -or [int]$answer -gt $items.Count) { Write-Host 'That number is not in the list.'; continue }
        $item = $items[[int]$answer - 1]
        Write-Host "This permanently deletes: $($item.Detail)" -ForegroundColor Yellow
        if ((Read-Host 'Type YES to delete it') -eq 'yes') { Remove-Leftover $item } else { Write-Host 'Kept.' }
    }
}

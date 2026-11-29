# Express Killer: fully closes ExpressVPN (app, helpers and service), then starts it again.
$dir = Join-Path $env:LOCALAPPDATA 'ExpressKiller'; New-Item -ItemType Directory -Force $dir | Out-Null
$logFile = Join-Path $dir 'log.txt'
function Log($m) { "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')  $m" | Tee-Object -FilePath $logFile -Append | Out-Null }
try {
  Log "=== run as $env:USERNAME on $env:COMPUTERNAME (admin: $(([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole('Administrators')))"
  $procs = Get-Process | Where-Object { $_.Name -match 'expressvpn' -or ($_.Path -and $_.Path -match 'ExpressVPN') }
  # Remember where the app is before closing it.
  $exe = ($procs | Where-Object { $_.Path -match 'ExpressVPN\.exe$' } | Select-Object -First 1).Path
  if (-not $exe) {
    $exe = @("${env:ProgramFiles(x86)}\ExpressVPN\expressvpn-ui\ExpressVPN.exe", "$env:ProgramFiles\ExpressVPN\expressvpn-ui\ExpressVPN.exe",
             "${env:ProgramFiles(x86)}\ExpressVPN\ExpressVPN.exe", "$env:ProgramFiles\ExpressVPN\ExpressVPN.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
  }
  if (-not $exe) { $exe = (Get-ChildItem "$env:ProgramFiles", "${env:ProgramFiles(x86)}" -Recurse -Filter ExpressVPN.exe -ErrorAction SilentlyContinue | Select-Object -First 1).FullName }
  Log "app: $exe"
  $svcs = Get-Service | Where-Object { $_.Name -match 'expressvpn' -or $_.DisplayName -match 'ExpressVPN' }
  Log "services: $(($svcs | ForEach-Object { "$($_.Name)=$($_.Status)" }) -join ', ')"
  foreach ($s in $svcs) { try { Stop-Service $s.Name -Force -ErrorAction Stop; Log "stopped service $($s.Name)" } catch { Log "could not stop service $($s.Name): $_" } }
  foreach ($p in $procs) { try { Stop-Process -Id $p.Id -Force -ErrorAction Stop; Log "killed $($p.Name) ($($p.Id)) $($p.Path)" } catch { Log "could not kill $($p.Name) ($($p.Id)): $_" } }
  Start-Sleep 3
  Get-Process | Where-Object { $_.Name -match 'expressvpn' } | ForEach-Object { Stop-Process -Id $_.Id -Force -ErrorAction SilentlyContinue; Log "killed leftover $($_.Name) ($($_.Id))" }
  Start-Sleep 5
  foreach ($s in $svcs) { try { Start-Service $s.Name -ErrorAction Stop; Log "started service $($s.Name)" } catch { Log "could not start service $($s.Name): $_" } }
  Start-Sleep 3
  if ($exe) { Start-Process $exe; Log "started app" } else { Log "ExpressVPN.exe not found, app not started" }
  Start-Sleep 10
  Log "now running: $((Get-Process | Where-Object { $_.Name -match 'expressvpn' } | ForEach-Object Name) -join ', ')"
} catch { Log "ERROR: $_" }

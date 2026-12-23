# Made-up test file: copies Documents to a dated folder on D:
$source = "$env:USERPROFILE\Documents"
$dest = "D:\Backup\$(Get-Date -Format yyyy-MM-dd)"
New-Item -ItemType Directory -Force -Path $dest | Out-Null
Copy-Item -Path "$source\*" -Destination $dest -Recurse
Write-Host "Copied to $dest"

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
Write-Host "Starting Antigravity Native Bridge..."
node "$PSScriptRoot\server.mjs"

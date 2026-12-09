<#
.SYNOPSIS
Supervised standalone launcher & service manager for Antigravity Native Bridge.

.EXAMPLE
  .\start-bridge.ps1                 # Start with crash-recovery watchdog
  .\start-bridge.ps1 -Once           # Start once without watchdog
  .\start-bridge.ps1 -Status         # Check running bridge health & endpoints
  .\start-bridge.ps1 -Stop           # Stop running bridge on configured port
  .\start-bridge.ps1 -InstallStartup # Register per-user logon Scheduled Task
#>
param(
    [switch]$Once,
    [switch]$Status,
    [switch]$Stop,
    [switch]$Restart,
    [switch]$InstallStartup,
    [switch]$UninstallStartup
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$cfgPath = Join-Path $PSScriptRoot "bridge-config.json"
$port = 4420
$lanHost = ""
$tsHost = ""
$tsUrlCfg = ""
if (Test-Path $cfgPath) {
    try {
        $cfg = Get-Content $cfgPath -Raw | ConvertFrom-Json
        if ($cfg.port) { $port = [int]$cfg.port }
        if ($cfg.lanHost) { $lanHost = [string]$cfg.lanHost }
        if ($cfg.tailscaleHost) { $tsHost = [string]$cfg.tailscaleHost }
        if ($cfg.tailscaleUrl) { $tsUrlCfg = [string]$cfg.tailscaleUrl }
    } catch {}
}

$taskName = "CybrRemoteBridge"
$serverJs = Join-Path $PSScriptRoot "server.mjs"
$lsEnvPath = Join-Path $PSScriptRoot "ls-env.json"
$pidFile = Join-Path $PSScriptRoot "bridge.pid"

function Sync-LsEnvFromEnvironment {
    $addr = [string]$env:ANTIGRAVITY_LS_ADDRESS
    $tok = [string]$env:ANTIGRAVITY_CSRF_TOKEN
    if ([string]::IsNullOrWhiteSpace($addr) -or [string]::IsNullOrWhiteSpace($tok)) { return $false }
    try {
        $existing = $null
        if (Test-Path $lsEnvPath) {
            $existing = Get-Content $lsEnvPath -Raw | ConvertFrom-Json
        }
        if ($existing -and $existing.lsAddress -eq $addr -and $existing.csrfToken -eq $tok) { return $false }
        $payload = [ordered]@{
            lsAddress = $addr
            csrfToken = $tok
            updatedAt = (Get-Date).ToUniversalTime().ToString("o")
        } | ConvertTo-Json
        [System.IO.File]::WriteAllText($lsEnvPath, $payload, (New-Object System.Text.UTF8Encoding $false))
        return $true
    } catch {
        return $false
    }
}

function Stop-ExistingBridgeListener {
    param([int]$ListenPid)
    if ($ListenPid -le 0) { return $false }
    $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$ListenPid" -ErrorAction SilentlyContinue
    if ($proc -and $proc.CommandLine -match "server\.mjs") {
        Stop-Process -Id $ListenPid -Force -ErrorAction SilentlyContinue
        Start-Sleep -Milliseconds 300
        return $true
    }
    return $false
}

function Get-LatestBridgeSourceWriteTime {
    try {
        $latest = Get-ChildItem $PSScriptRoot -Filter *.mjs -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($latest) { return $latest.LastWriteTime }
    } catch {}
    return [DateTime]::MinValue
}

function Get-BridgeListenerPid {
    try {
        $conn = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($conn -and $conn.OwningProcess) {
            return [int]$conn.OwningProcess
        }
    } catch {}
    return 0
}

function Show-BridgeStatus {
    $healthUrl = "http://127.0.0.1:$port/health"
    try {
        $h = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 3
        Write-Host "CybrRemote Bridge RUNNING on port $port"
        if ($lanHost) { Write-Host "  LAN:       http://${lanHost}:${port}" }
        if ($tsUrlCfg) { Write-Host "  Tailscale: $tsUrlCfg" }
        elseif ($tsHost) { Write-Host "  Tailscale: http://${tsHost}:${port}" }
        Write-Host ("  Providers: LS={0} (reachable={1}) | Codex={2} ({3} active) | Claude={4} ({5} active, {6}) | agyACP={7}" -f `
            $h.lsConnected, $h.lsReachable, $h.codexEnabled, $h.codexRunningCount, $h.claudeEnabled, $h.claudeRunningCount, $h.claudeAuthMode, $h.agyReady)
        return $true
    } catch {
        Write-Host "CybrRemote Bridge NOT reachable on port $port."
        return $false
    }
}

if ($InstallStartup) {
    $psExe = (Get-Process -Id $PID).Path
    $argStr = "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    $action = New-ScheduledTaskAction -Execute $psExe -Argument $argStr -WorkingDirectory $PSScriptRoot
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Description "CybrRemote native bridge watchdog" -Force | Out-Null
    Write-Host "Registered per-user Scheduled Task '$taskName'."
    exit 0
}

if ($UninstallStartup) {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "Removed Scheduled Task '$taskName'."
    exit 0
}

if ($Status) {
    $ok = Show-BridgeStatus
    exit $(if ($ok) { 0 } else { 1 })
}

if ($Stop) {
    $stopped = $false
    $listenPid = Get-BridgeListenerPid
    if ($listenPid -gt 0) {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$listenPid" -ErrorAction SilentlyContinue
        if ($proc -and $proc.CommandLine -match "server\.mjs") {
            Stop-Process -Id $listenPid -Force -ErrorAction SilentlyContinue
            Write-Host "Stopped CybrRemote Bridge (PID $listenPid)."
            $stopped = $true
        } else {
            Write-Warning "Port $port is owned by PID $listenPid ($($proc.Name)); not terminating unrelated process."
        }
    }
    if (Test-Path $pidFile) { Remove-Item $pidFile -Force -ErrorAction SilentlyContinue }
    if (-not $stopped) { Write-Host "No running CybrRemote Bridge found on port $port." }
    exit 0
}

$syncedLs = Sync-LsEnvFromEnvironment
if ($syncedLs) {
    Write-Host "Synced fresh LS credentials to ls-env.json."
}

$existingPid = Get-BridgeListenerPid
if ($existingPid -gt 0) {
    $shouldReplace = [bool]$Restart
    $reason = if ($Restart) { "-Restart requested" } else { "" }
    if (-not $shouldReplace) {
        try {
            $existingProc = Get-Process -Id $existingPid -ErrorAction SilentlyContinue
            $latestSrc = Get-LatestBridgeSourceWriteTime
            if ($existingProc -and $latestSrc -gt $existingProc.StartTime) {
                $shouldReplace = $true
                $reason = "newer bridge code on disk"
            } else {
                $h = Invoke-RestMethod -Uri "http://127.0.0.1:$port/health" -TimeoutSec 3
                if ($syncedLs) { Start-Sleep -Milliseconds 600; $h = Invoke-RestMethod -Uri "http://127.0.0.1:$port/health" -TimeoutSec 3 }
                if (-not $h.ok) {
                    $shouldReplace = $true
                    $reason = "unhealthy bridge status"
                }
            }
        } catch {
            $shouldReplace = $true
            $reason = "unresponsive bridge /health"
        }
    }
    if ($shouldReplace) {
        Write-Host "Replacing running bridge (PID $existingPid, reason: $reason)..."
        if (-not (Stop-ExistingBridgeListener -ListenPid $existingPid)) {
            throw "Port $port is busy and owned by non-bridge PID $existingPid."
        }
        if (Test-Path $pidFile) { Remove-Item $pidFile -Force -ErrorAction SilentlyContinue }
    } else {
        Write-Host "Port $port already has an active healthy listener (PID $existingPid)."
        Show-BridgeStatus | Out-Null
        exit 0
    }
}

$nodeCmd = Get-Command node -ErrorAction SilentlyContinue
if (-not $nodeCmd) { throw "Node.js not found on PATH." }

if ($Once) {
    Write-Host "Starting Antigravity Native Bridge (single run)..."
    & $nodeCmd.Source $serverJs
    exit $LASTEXITCODE
}

Write-Host "Starting Antigravity Native Bridge (supervised watchdog)..."
$backoffSec = 2
$cleanExit = $false
$proc = $null
try {
    while (-not $cleanExit) {
        Sync-LsEnvFromEnvironment | Out-Null
        $proc = Start-Process -FilePath $nodeCmd.Source -ArgumentList "`"$serverJs`"" -WorkingDirectory $PSScriptRoot -NoNewWindow -PassThru
        Set-Content -Path $pidFile -Value $proc.Id -Encoding ASCII
        $startAt = Get-Date
        $proc.WaitForExit()
        $code = $proc.ExitCode
        Remove-Item $pidFile -Force -ErrorAction SilentlyContinue

        if ($code -eq 0) {
            $cleanExit = $true
            break
        }
        if (((Get-Date) - $startAt).TotalSeconds -ge 60) {
            $backoffSec = 2
        }
        Write-Warning "Bridge exited unexpectedly with code $code. Restarting in ${backoffSec}s..."
        Start-Sleep -Seconds $backoffSec
        $backoffSec = [Math]::Min(30, $backoffSec * 2)
    }
} finally {
    if ($proc -and -not $proc.HasExited) {
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
    }
}

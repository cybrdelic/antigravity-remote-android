<#
.SYNOPSIS
On-device Android + Bridge smoke test script for CybrRemote via ADB.
#>
param(
    [string]$Serial = "",
    [int]$BridgePort = 4420
)

$ErrorActionPreference = "Stop"
$adb = "C:\android-build\sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { throw "adb not found at $adb" }

if (-not $Serial) {
    $lines = & $adb devices | Select-String "\tdevice$"
    if (-not $lines) { throw "No connected ADB device found." }
    $Serial = ($lines[0].ToString() -split "\s+")[0]
}
Write-Host "Using ADB device: $Serial"

Write-Host "1/4 Verifying Bridge /health..."
$h = Invoke-RestMethod -Uri "http://127.0.0.1:$BridgePort/health" -TimeoutSec 4
if (-not $h.ok) { throw "Bridge health check failed" }
Write-Host ("  Bridge OK: LS={0} Codex={1} Claude={2} ({3}) agyACP={4}" -f $h.lsConnected, $h.codexEnabled, $h.claudeEnabled, $h.claudeAuthMode, $h.agyReady)

Write-Host "2/4 Verifying package installed & restarting MainActivity cleanly..."
$pkg = & $adb -s $Serial shell pm path com.cybrdelic.antigravity
if (-not $pkg) { throw "Package com.cybrdelic.antigravity not installed on $Serial" }
& $adb -s $Serial logcat -c
& $adb -s $Serial shell am force-stop com.cybrdelic.antigravity
& $adb -s $Serial shell am start -W -n "com.cybrdelic.antigravity/.MainActivity" | Out-Host
Start-Sleep -Seconds 3

Write-Host "3/4 Capturing UI hierarchy dump..."
$dumpPath = "/sdcard/cybr_smoke_ui.xml"
& $adb -s $Serial shell uiautomator dump $dumpPath | Out-Host
$xml = & $adb -s $Serial shell cat $dumpPath
& $adb -s $Serial shell rm -f $dumpPath
if ($xml -notmatch "com\.cybrdelic\.antigravity") {
    throw "UI dump did not show com.cybrdelic.antigravity in foreground"
}
Write-Host "  Foreground UI tree verified (com.cybrdelic.antigravity visible)."

Write-Host "4/4 Checking logcat for fatal runtime errors..."
$fatal = & $adb -s $Serial logcat -d *:S AndroidRuntime:E | Select-String "com\.cybrdelic\.antigravity|FATAL EXCEPTION"
if ($fatal) {
    $fatal | Out-Host
    throw "Fatal AndroidRuntime exception detected in logcat"
}
Write-Host "DEVICE SMOKE TEST PASSED."

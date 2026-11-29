$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
$backendDir = Join-Path $projectRoot 'backend'
$desktopDir = Join-Path $projectRoot 'desktop'
$backendExe = Join-Path $backendDir 'dist\server.js'
$electronExe = Join-Path $desktopDir 'node_modules\electron\dist\electron.exe'

if (-not (Test-Path -LiteralPath $backendExe) -or -not (Test-Path -LiteralPath $electronExe)) {
    throw 'Dependencies or build outputs are missing. Follow the build steps in README.md first.'
}

try {
    Invoke-RestMethod -Uri 'http://127.0.0.1:8787/health' -TimeoutSec 2 | Out-Null
} catch {
    Start-Process -FilePath 'node.exe' -ArgumentList 'dist/server.js' -WorkingDirectory $backendDir -WindowStyle Hidden
    $ready = $false
    for ($attempt = 0; $attempt -lt 20; $attempt++) {
        Start-Sleep -Milliseconds 500
        try { Invoke-RestMethod -Uri 'http://127.0.0.1:8787/health' -TimeoutSec 2 | Out-Null; $ready = $true; break } catch { }
    }
    if (-not $ready) { throw 'The local backend did not start. Check backend configuration and port 8787.' }
}

$adbCommand = Get-Command adb -ErrorAction SilentlyContinue
if ($adbCommand) {
    $connected = adb devices | Select-String "\sdevice$"
    if ($connected) { adb reverse tcp:8787 tcp:8787 | Out-Null }
}

Start-Process -FilePath $electronExe -ArgumentList '.' -WorkingDirectory $desktopDir

param([string[]]$Tasks = @(':app:assembleDebug', ':app:testDebugUnitTest', ':app:lintDebug'))
$ErrorActionPreference = 'Stop'
$projectDirectory = Split-Path -Parent $PSScriptRoot
$localCmake = Join-Path $projectDirectory '.native-tools\cmake\bin'
if (Test-Path -LiteralPath $localCmake) { $env:PATH = $localCmake + [IO.Path]::PathSeparator + $env:PATH }
Push-Location $projectDirectory
try {
    & .\gradlew.bat @Tasks --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed.' }
} finally { Pop-Location }

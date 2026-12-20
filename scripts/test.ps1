$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot
try {
    if (-not (Test-Path "out\test\com\catalogsearch\TestRunner.class")) {
        & "$PSScriptRoot\build.ps1"
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    java -cp "out\main;out\test" com.catalogsearch.TestRunner
    exit $LASTEXITCODE
} finally {
    Pop-Location
}

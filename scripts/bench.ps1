param(
    [int]$Docs = 10000,
    [int]$Iterations = 500,
    [int]$Warmup = 100
)
$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot
try {
    if (-not (Test-Path "out\bench\com\catalogsearch\SearchBenchmark.class")) {
        & "$PSScriptRoot\build.ps1"
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    java -cp "out\main;out\bench" com.catalogsearch.SearchBenchmark --docs $Docs --iterations $Iterations --warmup $Warmup
    exit $LASTEXITCODE
} finally {
    Pop-Location
}

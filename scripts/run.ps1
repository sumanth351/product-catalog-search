param(
    [int]$Port = 8080,
    [string]$Data = "data/sample_catalog.json",
    [string]$Ranker = "bm25f",
    [string]$BindHost = "127.0.0.1"
)
$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot
try {
    if (-not (Test-Path "out\main\com\catalogsearch\Main.class")) {
        & "$PSScriptRoot\build.ps1"
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    java -cp "out\main" com.catalogsearch.Main --host $BindHost --port $Port --data $Data --ranker $Ranker
    exit $LASTEXITCODE
} finally {
    Pop-Location
}

$ErrorActionPreference = "Stop"

$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot
try {
    New-Item -ItemType Directory -Force -Path "out\main", "out\test", "out\bench" | Out-Null

    $mainSources = Get-ChildItem -Path "src\main\java" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    Write-Host "Compiling main sources ($($mainSources.Count) files)..."
    javac --release 17 -encoding UTF-8 -d "out\main" $mainSources
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $testSources = Get-ChildItem -Path "src\test\java" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    Write-Host "Compiling test sources ($($testSources.Count) files)..."
    javac --release 17 -encoding UTF-8 -cp "out\main" -d "out\test" $testSources
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $benchSources = Get-ChildItem -Path "src\bench\java" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    Write-Host "Compiling benchmark sources ($($benchSources.Count) files)..."
    javac --release 17 -encoding UTF-8 -cp "out\main" -d "out\bench" $benchSources
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "Build succeeded."
} finally {
    Pop-Location
}

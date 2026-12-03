param([switch]$RunDemo)
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Push-Location $Root
try {
    New-Item -ItemType Directory -Force -Path "out\main", "out\test" | Out-Null
    $mainSources = Get-ChildItem -Path "src\main\java" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    & javac --release 25 -d "out\main" @mainSources
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $testSources = Get-ChildItem -Path "src\test\java" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    & javac --release 25 -cp "out\main" -d "out\test" @testSources
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    & java -ea -cp "out\main;out\test" io.github.sudhanshu.kvstore.TestSuite
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    if ($RunDemo) {
        Write-Host ""
        & java -cp "out\main" io.github.sudhanshu.kvstore.Main demo
    }
} finally {
    Pop-Location
}

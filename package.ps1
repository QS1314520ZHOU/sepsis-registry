$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

Push-Location (Join-Path $root 'frontend')
try {
    & npm run build
    if ($LASTEXITCODE -ne 0) { throw "Frontend build failed (exit $LASTEXITCODE)" }
} finally {
    Pop-Location
}

Push-Location (Join-Path $root 'backend')
try {
    $staticOutput = Join-Path $root 'backend\target\classes\static'
    if (Test-Path -LiteralPath $staticOutput) {
        Remove-Item -LiteralPath $staticOutput -Recurse -Force
    }
    & mvn package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "Backend package failed (exit $LASTEXITCODE)" }
    Copy-Item -LiteralPath (Join-Path $root 'backend\src\main\resources\application.yml') -Destination (Join-Path $root 'backend\target\application.yml') -Force
} finally {
    Pop-Location
}

Write-Output "Packaged: $(Join-Path $root 'backend/target/sepsis-registry-full.jar')"

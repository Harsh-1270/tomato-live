param(
    [switch]$FrontendOnly,
    [switch]$BackendOnly,
    [switch]$RunTests
)

$ErrorActionPreference = "Stop"

$DeployDir = $PSScriptRoot
$RootDir = Split-Path -Parent $DeployDir
$BackendDir = Join-Path $RootDir "backend"
$FrontendDir = Join-Path $RootDir "frontend"

if (-not $FrontendOnly) {
    Write-Host "==> Building Backend JAR in $BackendDir..." -ForegroundColor Cyan
    Push-Location $BackendDir
    try {
        if ($RunTests) {
            & .\mvnw.cmd -B clean package
        } else {
            & .\mvnw.cmd -B clean package "-DskipTests"
        }
        if ($LASTEXITCODE -ne 0) {
            throw "Backend Maven build failed with exit code $LASTEXITCODE"
        }

        $jar = Get-ChildItem (Join-Path $BackendDir "target") -Filter "*.jar" |
            Where-Object { $_.Name -notlike "*.original" -and $_.Name -notlike "*-plain.jar" } |
            Select-Object -First 1
        if (-not $jar) {
            throw "No executable Spring Boot JAR found under target/"
        }

        Copy-Item $jar.FullName (Join-Path $DeployDir "TomatoLiveBackend.jar") -Force
        Write-Host "    Updated Deployment\TomatoLiveBackend.jar from $($jar.Name)" -ForegroundColor Green
    } finally {
        Pop-Location
    }
}

if (-not $BackendOnly) {
    if (-not (Test-Path $FrontendDir)) {
        throw "Frontend directory not found: $FrontendDir"
    }
    Write-Host "==> Building React Frontend in $FrontendDir..." -ForegroundColor Cyan
    Push-Location $FrontendDir
    try {
        & npm.cmd run build
        if ($LASTEXITCODE -ne 0) {
            throw "Frontend build failed with exit code $LASTEXITCODE"
        }
        $DistDir = Join-Path $FrontendDir "dist"
        if (-not (Test-Path $DistDir)) {
            throw "Build directory 'dist' not found after Vite build."
        }

        $StaticDest = Join-Path $DeployDir "static"
        if (Test-Path $StaticDest) {
            Remove-Item $StaticDest -Recurse -Force
        }
        New-Item -ItemType Directory -Path $StaticDest -Force | Out-Null
        Copy-Item (Join-Path $DistDir "*") $StaticDest -Recurse -Force
        Write-Host "    Synced frontend dist\ into Deployment\static\" -ForegroundColor Green
    } finally {
        Pop-Location
    }
}

Write-Host "==> Deployment folder is ready. Start with Deployment\Run_TomatoLive.bat" -ForegroundColor Yellow

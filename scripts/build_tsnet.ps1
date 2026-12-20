param(
    [switch]$SkipAndroid
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Bridge = Join-Path $Root "tsnet-bridge"
$BinDir = Join-Path $Root "pc-controller\bin"
$GoExe = "C:\Program Files\Go\bin\go.exe"
if (-not (Test-Path $GoExe)) { $GoExe = "go" }

$env:PATH = "C:\Program Files\Go\bin;$env:USERPROFILE\go\bin;$env:PATH"

New-Item -ItemType Directory -Force -Path $BinDir | Out-Null
Set-Location $Bridge

Write-Host "Building argo-tsnet.exe for Windows PC..." -ForegroundColor Cyan
& $GoExe build -ldflags="-s -w" -o (Join-Path $BinDir "argo-tsnet.exe") ./cmd/argo-tsnet
if ($LASTEXITCODE -ne 0) { throw "Failed to build argo-tsnet.exe" }

if (-not $SkipAndroid) {
    $ndkCandidates = @(
        "$env:LOCALAPPDATA\Android\Sdk\ndk\android-ndk-r27c",
        (Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName)
    ) | Where-Object { $_ -and (Test-Path $_) }
    if (-not $ndkCandidates) { throw "Android NDK not found under $env:LOCALAPPDATA\Android\Sdk\ndk" }
    $ndkShort = cmd /c "for %I in (`"$($ndkCandidates[0])`") do @echo %~sI"
    $sdkShort = cmd /c "for %I in (`"$env:LOCALAPPDATA\Android\Sdk`") do @echo %~sI"
    $javaDir = if ($env:JAVA_HOME -and (Test-Path $env:JAVA_HOME)) { $env:JAVA_HOME } else { "C:\Program Files\Android\Android Studio\jbr" }
    $javaShort = cmd /c "for %I in (`"$javaDir`") do @echo %~sI"

    $env:JAVA_HOME = $javaShort
    $env:ANDROID_HOME = $sdkShort
    $env:ANDROID_NDK_HOME = $ndkShort
    $env:PATH = "$javaShort\bin;$env:PATH"

    Write-Host "Building argo-tsnet.aar for Android (arm64)..." -ForegroundColor Cyan
    $OutAar = Join-Path $Bridge "argo-tsnet.aar"
    Remove-Item $OutAar -Force -ErrorAction SilentlyContinue
    & "$env:USERPROFILE\go\bin\gomobile.exe" bind -target=android/arm64 -androidapi 26 -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o $OutAar ./mobile
    if ($LASTEXITCODE -ne 0) { throw "Failed to build argo-tsnet.aar" }

    foreach ($app in @("android-agent", "android-admin")) {
        $libDir = Join-Path $Root "$app\app\libs"
        New-Item -ItemType Directory -Force -Path $libDir | Out-Null
        Copy-Item $OutAar (Join-Path $libDir "argo-tsnet.aar") -Force
    }
}

Write-Host "SUCCESS: Embedded tsnet binaries built!" -ForegroundColor Green

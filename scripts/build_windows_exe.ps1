param(
    [string]$Version = "v4.0.0"
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$PcDir = Join-Path $Root "pc-controller"
$ExeName = "Argo-Windows-$Version"

Write-Host "Installing Python requirements and PyInstaller..." -ForegroundColor Cyan
Set-Location $PcDir
python -m pip install --upgrade pip
python -m pip install -r requirements.txt pyinstaller

$TsnetBin = Join-Path $PcDir "bin\argo-tsnet.exe"
$ExtraData = @()
if (Test-Path $TsnetBin) {
  $ExtraData += @("--add-data", "bin/argo-tsnet.exe;bin")
}

Write-Host "Building $ExeName.exe..." -ForegroundColor Cyan
pyinstaller `
  --noconfirm `
  --clean `
  --onefile `
  --windowed `
  --name $ExeName `
  --icon "app/static/fleetpulse.ico" `
  --add-data "app/static;app/static" `
  @ExtraData `
  --hidden-import "uvicorn.logging" `
  --hidden-import "uvicorn.loops" `
  --hidden-import "uvicorn.loops.auto" `
  --hidden-import "uvicorn.protocols" `
  --hidden-import "uvicorn.protocols.http" `
  --hidden-import "uvicorn.protocols.http.auto" `
  --hidden-import "uvicorn.protocols.websockets" `
  --hidden-import "uvicorn.protocols.websockets.auto" `
  --hidden-import "uvicorn.lifespan" `
  --hidden-import "uvicorn.lifespan.on" `
  --hidden-import "webview" `
  --hidden-import "pystray._win32" `
  --hidden-import "PIL._tkinter_finder" `
  --hidden-import "multipart" `
  desktop_app.py

$OutExe = Join-Path $PcDir "dist\$ExeName.exe"
$Hash = (Get-FileHash $OutExe -Algorithm SHA256).Hash.ToLower()
"$Hash  $ExeName.exe" | Out-File -FilePath "$OutExe.sha256" -Encoding ascii
Write-Host ""
Write-Host "SUCCESS: $OutExe" -ForegroundColor Green
Write-Host "SHA-256: $Hash" -ForegroundColor Green

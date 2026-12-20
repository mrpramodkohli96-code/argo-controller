param(
    [string]$Version = "v4.0.0",
    [string]$ExePath = "",
    [switch]$NoLaunch
)

$ErrorActionPreference = "Stop"
$InstallDir = Join-Path $env:LOCALAPPDATA "Programs\Argo"
$InstalledExe = Join-Path $InstallDir "Argo.exe"
$DataDir = Join-Path $env:LOCALAPPDATA "Argo"
$Root = Split-Path -Parent $PSScriptRoot
$LocalDistExe = Join-Path $Root "pc-controller\dist\Argo-Windows-$Version.exe"
$LocalDataSrc = Join-Path $Root "pc-controller\data"

Write-Host "Installing Argo $Version for Windows..." -ForegroundColor Cyan

# Stop any running instance so files are not locked
Get-CimInstance Win32_Process | Where-Object {
    ($_.Name -like "python*" -and $_.CommandLine -like "*desktop_app.py*") -or
    $_.Name -eq "Argo.exe"
} | ForEach-Object {
    Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
}
Start-Sleep -Milliseconds 600

# Resolve source executable
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
if ($ExePath -and (Test-Path $ExePath)) {
    Copy-Item -Path $ExePath -Destination $InstalledExe -Force
} elseif (Test-Path $LocalDistExe) {
    Copy-Item -Path $LocalDistExe -Destination $InstalledExe -Force
} else {
    throw "Installer executable not found. Build it first with scripts\build_windows_exe.ps1 or pass -ExePath <path-to-exe>."
}

# Create persistent data directory (%LOCALAPPDATA%\Argo) and migrate legacy data if present
New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
if (Test-Path $LocalDataSrc) {
    foreach ($name in @("settings.json", "secret.key")) {
        $sf = Join-Path $LocalDataSrc $name
        $df = Join-Path $DataDir $name
        if ((Test-Path $sf) -and (-not (Test-Path $df))) {
            Copy-Item -Path $sf -Destination $df -Force
            Write-Host "Migrated $name -> $DataDir" -ForegroundColor DarkGray
        }
    }
    Get-ChildItem -Path $LocalDataSrc -Filter "*.db" -ErrorAction SilentlyContinue | ForEach-Object {
        $df = Join-Path $DataDir $_.Name
        if (-not (Test-Path $df)) {
            Copy-Item -Path $_.FullName -Destination $df -Force
            Write-Host "Migrated $($_.Name) -> $DataDir" -ForegroundColor DarkGray
        }
    }
}

# Create Desktop and Start Menu shortcuts
$sh = New-Object -ComObject WScript.Shell
$shortcuts = @(
    (Join-Path ([Environment]::GetFolderPath("Desktop")) "Argo.lnk"),
    (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Argo.lnk")
)
foreach ($lnkPath in $shortcuts) {
    $lnk = $sh.CreateShortcut($lnkPath)
    $lnk.TargetPath = $InstalledExe
    $lnk.Arguments = ""
    $lnk.WorkingDirectory = $InstallDir
    $lnk.IconLocation = "$InstalledExe,0"
    $lnk.Description = "Argo - Private Multi-Device PC Controller"
    $lnk.Save()
}

Write-Host ""
Write-Host "SUCCESS: Argo installed to $InstalledExe" -ForegroundColor Green
Write-Host "Data & settings stored in: $DataDir" -ForegroundColor Green
Write-Host "Shortcuts created on Desktop and Start Menu." -ForegroundColor Green

if (-not $NoLaunch) {
    Start-Process -FilePath $InstalledExe -WorkingDirectory $InstallDir
}

<#
.SYNOPSIS
One-time ADB provisioning helper for FleetPulse Android Agent.
Grants runtime permissions, battery optimization exemption, Accessibility service,
and optionally sets FleetPulse as Device Owner (for full silent MDM control).
Note: Device Owner requires a device with no existing Google/work accounts added yet.
#>

param(
    [switch]$SetDeviceOwner
)

$ErrorActionPreference = "Continue"
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
    $adb = "adb"
}

$pkg = "com.fleet.controller"
Write-Host "Checking connected Android devices..." -ForegroundColor Cyan
& $adb devices

$perms = @(
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.CALL_PHONE",
    "android.permission.CAMERA",
    "android.permission.RECORD_AUDIO",
    "android.permission.READ_SMS",
    "android.permission.SEND_SMS",
    "android.permission.READ_CONTACTS",
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.WRITE_SECURE_SETTINGS"
)

foreach ($p in $perms) {
    Write-Host "Granting $p..."
    & $adb shell pm grant $pkg $p 2>$null
}

Write-Host "Allowing All Files Access & restricted settings..."
& $adb shell appops set $pkg MANAGE_EXTERNAL_STORAGE allow 2>$null
& $adb shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow 2>$null

Write-Host "Exempting from battery optimization..."
& $adb shell dumpsys deviceidle whitelist "+$pkg"

Write-Host "Enabling Accessibility Service..."
& $adb shell settings put secure enabled_accessibility_services "$pkg/$pkg.service.RemoteAccessibilityService"
& $adb shell settings put secure accessibility_enabled 1

Write-Host "Enabling Notification Listener..."
& $adb shell cmd notification allow_listener "$pkg/$pkg.service.AgentNotificationService"

if ($SetDeviceOwner) {
    Write-Host "Setting Device Owner (MDM)..." -ForegroundColor Yellow
    & $adb shell dpm set-device-owner "$pkg/.service.AgentDeviceAdminReceiver"
}

Write-Host "Done! Open FleetPulse Agent on the phone to pair with your PC." -ForegroundColor Green

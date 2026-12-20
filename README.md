# FleetPulse — Multi-Device PC Controller

Control multiple Android phones from your Windows PC over **Wi-Fi** or **Mobile Internet (4G/5G)** with account login, one-time pairing, real-time GPS location tracking, and full remote device control.

## Components
1. **PC Controller & Relay Server (`pc-controller/`)**
   - Python FastAPI + WebSocket relay server + native desktop window (`pywebview`) with browser mode (`--web`).
   - SQLite persistence (`pc-controller/data/fleet.db`) for accounts, paired devices, GPS location trails, and command logs.
2. **Android Companion Agent (`android-agent/`)**
   - Persistent `ForegroundService` with automatic Wi-Fi ↔ 4G/5G Mobile Data reconnect and boot auto-start.
   - Real-time GPS & Network location tracker (`LocationManager`).
   - Full remote touch/swipe/keys/text input & UI Tree inspector (`RemoteAccessibilityService`).
   - Live screen mirror streamer (`ScreenCaptureService` via `MediaProjection`).
   - Hardware & phone controls (lock, alarm ring/stop, torch, volume, dial/call, clipboard, installed apps launcher, notification mirror).
   - Device Admin & Device Owner MDM policies (`AgentDeviceAdminReceiver`).

3. **Android Admin App (`android-admin/`)** — *Separate app (`com.argo.admin`) for your own Android phone*:
   - Full mobile remote console matching the Windows PC app: Dashboard & diagnostics (24h battery curve, PIN/Pattern unlock, app launcher, call/URL/volume controls), Live Screen Mirror + touch/swipe, Live Camera Viewfinder + Photo/Video/Voice/Screen recorders, Live GPS trail & Geofences + Lost Mode, Photos/Files browser & uploader, SMS/WhatsApp/Call Log/Contacts, Live Device Settings & Storage Analyzer, Personal Wi-Fi LAN scanner, and Smart Automations.
   - Connect with 1 tap by scanning the **Admin Link QR** in PC **Settings → Link Android Admin App** (or sign in with email/password), with encrypted `ntfy.sh` auto-discovery when the PC tunnel URL rotates.

## Quick Start (PC App)
1. Install Python dependencies (already verified with Python 3.15):
   ```powershell
   cd pc-controller
   pip install -r requirements.txt
   ```
2. Launch the PC Desktop App (or double-click `scripts\start_pc_app.bat`):
   ```powershell
   python desktop_app.py
   ```
   (Pass `--web` to open in your default browser instead of the desktop window.)
3. Create your FleetPulse operator account on first launch.

## Pairing & Controlling Over Wi-Fi vs Mobile Internet (4G/5G)
- **On Local Wi-Fi**: Click **Pair Device** in the PC app. Use the detected `http://<PC-LAN-IP>:8765` URL in the Android app and pair via **Login Pair** (email + password) or the **6-Digit Code**.
- **Over Mobile Internet (4G/5G anywhere)**:
  1. Expose port `8765` securely using a tunnel such as Cloudflare Tunnel (`cloudflared tunnel --url http://127.0.0.1:8765`), Tailscale Funnel, or router port-forwarding.
  2. Open **Wi-Fi & Mobile Relay** in the PC app and save that `https://...` URL as the Public / Relay Server URL.
  3. On your Android phone, enter that `https://...` URL and sign in once — the phone stays connected across Wi-Fi and 4G/5G switches automatically.

## Building & Installing the Android APK
1. Build the debug APK using Gradle:
   ```powershell
   cd android-agent
   gradle :app:assembleDebug
   ```
   (Or open `android-agent/` in Android Studio and click **Run**.)
2. Install the APK on your Android phone (`adb install app\build\outputs\apk\debug\app-debug.apk`).
3. Open **FleetPulse Agent** on the phone and complete the **One-Time Permissions Setup** checklist (Location, Battery Exemption, Accessibility, Device Admin, Notification Access).
   - **Optional 1-Click USB Provisioning (including Device Owner MDM)**:
     ```powershell
     .\scripts\provision_device_owner.ps1
     # Or with full Device Owner MDM (requires no Google accounts added yet on device):
     .\scripts\provision_device_owner.ps1 -SetDeviceOwner
     ```

## Building & Linking the Android Admin App (`android-admin/`)
1. Build the debug APK using Gradle:
   ```powershell
   cd android-admin
   gradle :app:assembleDebug
   ```
   Output APK: `android-admin/app/build/outputs/apk/debug/app-debug.apk` (`com.argo.admin`, separate from `com.fleet.controller`).
2. Install **Argo Admin** on your personal Android phone.
3. On your Windows PC Argo app, open **Settings → Link Android Admin App → Generate Admin QR** and scan it in **Argo Admin** (works over Wi-Fi or 4G/5G Cloudflare Tunnel).

## Android OS Permission Note
- Location, Background GPS, Accessibility remote control, Device Admin, Battery Exemption, and Notification Listener are **one-time grants** that persist across reboots.
- On standard non-rooted Android 10+, live screen capture (`MediaProjection`) requires confirming the OS "Start recording/casting" dialog once per screen-stream session; meanwhile, **Accessibility UI Snapshot** and **Remote Tap/Swipe/Keys** work anytime without that prompt.

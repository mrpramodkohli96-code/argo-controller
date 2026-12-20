<div align="center">

# Argo

**Multi-Device Android & Windows Command Center**

Real-time remote control, live screen mirroring, locked-speaker walkie-talkie, GPS tracking with geofences, camera/voice/screen recorders, file & media management, and personal Wi-Fi device discovery — over **Wi-Fi** or **4G/5G** from anywhere.

![Version](https://img.shields.io/badge/version-4.0.0-d46b43?style=flat-square)
![Platform](https://img.shields.io/badge/platform-Windows%20%7C%20Android%208.0%2B-252420?style=flat-square)
![Stack](https://img.shields.io/badge/stack-Kotlin%20%7C%20Jetpack%20Compose%20%7C%20FastAPI-6e6a61?style=flat-square)
![Release](https://img.shields.io/badge/APKs-Signed%20Release-1f7a4d?style=flat-square)

[**Download Signed APKs**](https://github.com/mrpramodkohli96-code/argo-controller/releases/tag/v4.0.0) · [**Windows Installer**](#windows-installer) · [**Private Network (Tailscale)**](docs/TAILSCALE_PRIVATE_SETUP.md) · [**Architecture**](#architecture) · [**Features**](#features) · [**Quick Start**](#quick-start) · [**Build From Source**](#building-from-source)

</div>

---

## About Argo

**Argo** is a unified, self-hosted device controller built for managing multiple Android phones from either a **Windows PC** or your own **personal Android phone**. It pairs a lightweight Python relay server (`pc-controller/`) with two distinct Android applications:

| Component | Package / Runtime | Purpose |
| :--- | :--- | :--- |
| **Argo PC Controller** (`pc-controller/`) | Python · FastAPI · WebSocket · `pywebview` | Self-hosted relay server, SQLite persistence, Cloudflare Tunnel, ADB bridge, and Warm Alabaster desktop/web dashboard. |
| **Argo Admin** (`android-admin/`) | Android · Kotlin · Jetpack Compose (`com.argo.admin`) | Full-featured mobile admin console for **your personal device** — mirrors the Windows PC dashboard so you can control your fleet on the go. |
| **Argo Agent** (`android-agent/`) | Android · Kotlin (`com.fleet.controller`) | Persistent background companion installed on **managed target phone(s)** with automatic Wi-Fi ↔ 4G/5G reconnection, telemetry, GPS, remote input, and locked-speaker walkie-talkie playback. |

> **Design Philosophy:** Warm Alabaster Soft-Clay visual language (`#F4F2EC` light / warm charcoal dark), dynamic Material 3 accent palettes, single-click flows, zero cloud lock-in, and end-to-end encrypted endpoint auto-discovery.

---

## Downloads (Signed Release APKs)

Signed with the official **Argo Release Key** (V1 + V2 + V3 APK signature schemes). Because this repository is private, sign in to GitHub in your browser before opening the download links.

| App | File | Package / Runtime | Version | Download |
| :--- | :--- | :--- | :--- | :--- |
| **Argo Windows PC App** *(desktop + server)* | `Argo-Windows-v4.0.0.zip` | Windows (Python + `.exe` builder) | `v4.0.0` | [Download ZIP](https://github.com/mrpramodkohli96-code/argo-controller/releases/download/v4.0.0/Argo-Windows-v4.0.0.zip) |
| **Argo Admin** *(for your phone)* | `Argo-Admin-v4.0.0-signed.apk` | `com.argo.admin` | `v4.0.0` | [Download APK](https://github.com/mrpramodkohli96-code/argo-controller/releases/download/v4.0.0/Argo-Admin-v4.0.0-signed.apk) |
| **Argo Agent** *(for target phone)* | `Argo-Agent-v4.0.0-signed.apk` | `com.fleet.controller` | `v4.0.0` | [Download APK](https://github.com/mrpramodkohli96-code/argo-controller/releases/download/v4.0.0/Argo-Agent-v4.0.0-signed.apk) |
| **Checksums** | `SHA256SUMS.txt` | — | `v4.0.0` | [View SHA-256](https://github.com/mrpramodkohli96-code/argo-controller/releases/download/v4.0.0/SHA256SUMS.txt) |

All releases: [GitHub Releases](https://github.com/mrpramodkohli96-code/argo-controller/releases)

### Windows Installer
Build and install `Argo.exe` cleanly into `%LOCALAPPDATA%\Programs\Argo\Argo.exe` with Desktop & Start Menu shortcuts and persistent settings/database stored in `%LOCALAPPDATA%\Argo\`:

```powershell
.\scripts\build_windows_exe.ps1
.\scripts\install_windows.ps1
```

### Private Network Setup (Tailscale — No Public URL, No Credit Card)
See the full step-by-step guide in [**docs/TAILSCALE_PRIVATE_SETUP.md**](docs/TAILSCALE_PRIVATE_SETUP.md) to access Argo privately over Wi-Fi and 4G/5G using end-to-end encrypted WireGuard.

```text
Signing Certificate (SHA-256):
4904516168740492d55d98421f63136e5fbe66debdd8016a9bc338aae0f28cd7

APK Checksums (SHA-256):
ce2a2b058f40fe143fd6e04111fe8b9e02b6197154b380d1e5579a0f4bbd88b9  Argo-Admin-v4.0.0-signed.apk  (17 MB)
4902154f475911e0d4e106b8a940ccd4cd147ded7e5e51a73aa0b29dd1182db0  Argo-Agent-v4.0.0-signed.apk  (2.6 MB)
```

---

## Features

### Live Walkie-Talkie (Instant Push-to-Talk)
- **Zero dialing, ringing, or voicemail** — press and hold to stream live 16 kHz mono PCM voice over WebSocket.
- **Plays through the speaker even when locked** (`PARTIAL_WAKE_LOCK` + `USAGE_ALARM` loud mode that breaks through silent/vibrate profiles and automatically restores prior volume/speaker state).
- **Hands-Free Lock** and **Broadcast to All Phones** intercom mode.
- **Two-Way Reply** supported from PC Controller, Argo Admin, and Argo Agent.

### Remote Screen, Camera & Recorders
- **Live Screen Mirror & Remote Touch:** low-latency JPEG streaming with direct tap, drag-to-swipe, Back/Home/Recents/Shade/Quick Settings/Power actions, and Accessibility UI Tree snapshots.
- **Live Camera Viewfinder:** real-time Camera2 preview with lens discovery (Main, Ultra-Wide, Telephoto, Front), `1×–8×` zoom, flash/torch toggle, and mirror flip.
- **Photo, Video, Voice & Screen Recorders:** timed or **No Limit (until Stop)** capture with inline players, voice transcript/note support (`faster-whisper` ready on PC), and persistent capture history.

### Real-Time GPS, Geofences & Lost-Phone Mode
- Live tracking with `1s` / `5s` / `10s` / custom intervals and start/stop control.
- Interactive route trail map, animated **Timeline Playback Scrubber**, and Google Maps launch.
- Reverse geocoding (city, area, road, district, state, country, postal code).
- **Geofence Zones** with enter/exit alerts and optional auto-vibrate.
- One-click **Lost-Phone Mode** (locks device, forces `1s` GPS, triggers max siren, and snaps a front camera photo).

### Communication, Contacts & Notifications
- **SMS Manager:** Seen/Unread table, search, multi-select mark read/delete, quick send, and JSON backup export.
- **WhatsApp & Social Stream:** real-time notification feed (WhatsApp, Telegram, Instagram, etc.) with **Smart OTP detection** + one-tap copy and direct inline replies (`RemoteInput`).
- **Call Log & Contacts:** filter missed/incoming/outgoing calls, search contacts, one-tap dial, Answer/End Call/Speaker/Mute controls, and `.vcf` export.
- **Active Notifications & Accessibility UI Tree:** inspect notifications or tap any node remotely.

### Media, Files, Diagnostics & MDM
- **Photos & Videos Gallery:** searchable, sortable thumbnail grid with full-resolution pull/download and remote delete.
- **Full File Manager:** browse internal storage, upload files/APKs from PC or Argo Admin, pull downloads, edit text files remotely, create folders, rename, and delete.
- **Diagnostics & 24h Battery Curve:** live battery health/temp/voltage, SIM/carrier info, RAM/storage metrics, Free Memory boost, and SQLite telemetry history graph.
- **Remote Unlock:** save per-device PIN/password or **draw-once 3×3 Pattern Lock** locally for one-click unlock → Home.
- **Live Device System Settings:** toggle Wi-Fi, Bluetooth, Mobile Data, Airplane Mode, GPS, Developer Mode, Wireless Debugging, brightness, timeout, font scale, and animation speed.
- **Storage Analyzer & Backups:** category breakdown, largest-file offload, APK export, and remote APK installer.
- **Personal Wi-Fi Scanner & ADB Tools:** discover LAN devices, ping, open Web UI, and wirelessly pair/connect Android ADB (`IP:Port` + 6-digit code).
- **Smart Automations & Fleet Controls:** battery-threshold `IF → THEN` rules, **Command Palette (`Ctrl+K`)**, multi-device Broadcast commands, and command audit logs.

---

## Architecture

```text
┌─────────────────────┐      REST + WSS /ws/client      ┌──────────────────────┐
│    Argo Admin       │ ◄─────────────────────────────► │   Argo PC Server     │
│  (com.argo.admin)   │                                 │   FastAPI + SQLite   │
└─────────────────────┘                                 │  + Cloudflare Tunnel │
                                                        │   + Optional ADB     │
┌─────────────────────┐      REST + WSS /ws/client      │                      │
│   PC Desktop / Web  │ ◄─────────────────────────────► │  Port 8765 (LAN/4G)  │
│  (pywebview / UI)   │                                 └──────────┬───────────┘
└─────────────────────┘                                            │
                                                   REST + WSS /ws/device
                                                   + ntfy.sh Discovery
                                                                   │
                                                        ┌──────────▼───────────┐
                                                        │     Argo Agent       │
                                                        │(com.fleet.controller)│
                                                        │   ForegroundService  │
                                                        └──────────────────────┘
```

- **Local Wi-Fi & 4G/5G Anywhere:** Connects directly over LAN (`http://<PC-IP>:8765`) when local and seamlessly fails over to the Cloudflare Tunnel URL (`https://...trycloudflare.com`) on mobile data.
- **Encrypted Endpoint Auto-Discovery:** When the PC restarts and receives a new tunnel URL, both **Argo Agent** and **Argo Admin** automatically recover the new endpoint from an HMAC-authenticated encrypted `ntfy.sh` record derived from each account's `discovery_secret` — zero re-pairing required.

---

## Quick Start

### 1. PC Controller (`pc-controller/`)
```powershell
cd pc-controller
pip install -r requirements.txt
python desktop_app.py
```
*(Or double-click `scripts\start_pc_app.bat`. Pass `--web` to launch in a browser instead of the desktop window.)*

### 2. Link Argo Admin (Your Personal Phone)
1. Install **`Argo-Admin-v4.0.0-signed.apk`** from [Releases](https://github.com/mrpramodkohli96-code/argo-controller/releases/tag/v4.0.0).
2. On the Windows PC app, open **Settings → Link Android Admin App → Generate Admin QR**.
3. Open **Argo Admin** and tap **Scan Admin QR Code** (or enter the server URL + 6-digit code).
   - You can also sign in with email & password.

### 3. Pair Target Phone(s) with Argo Agent
1. Install **`Argo-Agent-v4.0.0-signed.apk`** on the target phone.
2. Click **+ Pair** in either the Windows PC app or **Argo Admin**.
3. Open **Argo Agent**, scan the QR code (or enter the 6-digit code), and complete the **One-Time Permissions Setup** checklist.
4. Optional USB provisioning (grants silent permissions / Device Owner MDM):
   ```powershell
   .\scripts\provision_device_owner.ps1
   # Optional Device Owner MDM (requires no Google accounts on device yet):
   .\scripts\provision_device_owner.ps1 -SetDeviceOwner
   ```

---

## Security & Privacy Notes

- **Self-Hosted Data:** Accounts, paired devices, GPS trails, audit logs, and captured media live locally in `pc-controller/data/` on your own PC.
- **Local Auto-Session Protection:** Passwordless `/api/auth/session` is strictly restricted to loopback (`127.0.0.1` / `::1`) and blocked (`HTTP 403`) on proxied or tunnel requests.
- **Tokenized Authentication:** PBKDF2-HMAC-SHA256 (`200,000` iterations) password hashing and HMAC-SHA256 signed JWT tokens for both user/admin and revocable device sessions.
- **Redacted Audit Logs:** Saved unlock passcodes are masked in audit logs; private release signing keys are never committed to Git.

---

## Building From Source

### Windows Standalone `.exe` (`pc-controller/`)
```powershell
.\scripts\build_windows_exe.ps1
```
Produces `pc-controller\dist\Argo-Windows-v4.0.0.exe` and its SHA-256 checksum. To build automatically on GitHub Actions, move `scripts/github-build-windows.yml.example` to `.github/workflows/build-windows.yml` and push from a token/machine with `workflow` scope.

### Android Admin (`android-admin/`)
```bash
cd android-admin
gradle :app:assembleRelease
```

### Android Agent (`android-agent/`)
```bash
cd android-agent
gradle :app:assembleRelease
```

### Signed Release Builds
Both `build.gradle.kts` files automatically sign release APKs when signing credentials are supplied via environment variables (`ARGO_KEYSTORE_PATH`, `ARGO_KEYSTORE_PASS`, `ARGO_KEY_ALIAS`, `ARGO_KEY_PASS`) or an untracked `keystore.properties` file (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

---

## Creator

Created by **Pramod Kumar Kohli (Ronnie)** · **Argo v4.0.0**

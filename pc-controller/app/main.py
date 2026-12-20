"""FastAPI application: auth, QR/login device pairing, REST APIs, and WebSocket relays."""

from __future__ import annotations

import asyncio
import base64
from contextlib import asynccontextmanager
import io
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import threading
import time
from typing import Any

import qrcode
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Query, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from .auth import create_token, hash_password, verify_password, verify_token
from .config import RESOURCE_DIR, get_data_dir, get_local_ips, load_settings, save_settings
from .database import Database
from .discovery import publish_endpoint
from .hub import FleetHub
from .tsnet_manager import TsnetManager
from .tunnel import TunnelManager

STATIC_DIR = RESOURCE_DIR / "app" / "static"


class RegisterRequest(BaseModel):
    email: str = Field(min_length=3, max_length=120)
    name: str = Field(min_length=1, max_length=80)
    password: str = Field(min_length=6, max_length=128)


class LoginRequest(BaseModel):
    email: str = Field(min_length=3, max_length=120)
    password: str = Field(min_length=1, max_length=128)


class SettingsUpdateRequest(BaseModel):
    public_url: str = Field(default="", max_length=255)
    cloudflare_tunnel_token: str = Field(default="", max_length=512)
    auto_tunnel: bool = True
    tsnet_enabled: bool = False
    tsnet_hostname: str = Field(default="argo-pc", max_length=63)
    tsnet_auth_key: str = Field(default="", max_length=255)
    location_interval_sec: int = Field(default=10, ge=1, le=3600)
    save_dir: str = Field(default="", max_length=512)
    save_subdir_by_type: bool = True


class TsnetStartRequest(BaseModel):
    auth_key: str = Field(default="", max_length=255)
    hostname: str = Field(default="argo-pc", max_length=63)


class RedeemAdminLinkRequest(BaseModel):
    code: str = Field(min_length=4, max_length=16)


class CreatePairingRequest(BaseModel):
    device_label: str = Field(default="", max_length=80)


class RedeemPairingRequest(BaseModel):
    code: str = Field(min_length=4, max_length=16)
    device_id: str | None = None
    device_name: str = Field(default="Android Phone", max_length=80)
    model: str = Field(default="", max_length=80)
    manufacturer: str = Field(default="", max_length=80)
    android_version: str = Field(default="", max_length=40)


class DirectLoginPairRequest(BaseModel):
    email: str = Field(min_length=3, max_length=120)
    password: str = Field(min_length=1, max_length=128)
    device_id: str | None = None
    device_name: str = Field(default="Android Phone", max_length=80)
    model: str = Field(default="", max_length=80)
    manufacturer: str = Field(default="", max_length=80)
    android_version: str = Field(default="", max_length=40)


class RenameDeviceRequest(BaseModel):
    name: str = Field(min_length=1, max_length=80)


class CommandRequest(BaseModel):
    command: str = Field(min_length=1, max_length=64)
    params: dict[str, Any] = Field(default_factory=dict)
    await_ack: bool = False


class BroadcastCommandRequest(BaseModel):
    device_ids: list[str] | None = None
    command: str = Field(min_length=1, max_length=64)
    params: dict[str, Any] = Field(default_factory=dict)


def _generate_qr_base64(content: str) -> str:
    img = qrcode.make(content)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return base64.b64encode(buf.getvalue()).decode("ascii")


def create_app(db_path: Path | None = None) -> FastAPI:
    db = Database(db_path=db_path)
    hub = FleetHub(db=db)
    settings_init = load_settings()
    port_num = int(settings_init.get("port", 8765))

    def _publish_all_users(pub_url: str) -> None:
        if os.environ.get("FLEET_DISABLE_TUNNEL") == "1":
            return
        local_urls = [f"http://{ip}:{port_num}" for ip in get_local_ips()]
        for sec in db.list_discovery_secrets():
            publish_endpoint(sec, pub_url, local_urls)

    tunnel = TunnelManager(port=port_num, on_url_ready=_publish_all_users)
    tsnet = TsnetManager(port=port_num)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        stop_event = asyncio.Event()

        async def _refresh_discovery_loop() -> None:
            while not stop_event.is_set():
                try:
                    await asyncio.wait_for(stop_event.wait(), timeout=10_800)
                except asyncio.TimeoutError:
                    eff = _effective_server_url()
                    if eff.startswith("https://"):
                        await asyncio.to_thread(_publish_all_users, eff)

        cur_cfg = load_settings()
        if cur_cfg.get("tsnet_enabled", False):
            tsnet.start()
        elif os.environ.get("FLEET_DISABLE_TUNNEL") != "1" and cur_cfg.get("auto_tunnel", True):
            tunnel.start()
        bg_task = asyncio.create_task(_refresh_discovery_loop())
        try:
            yield
        finally:
            stop_event.set()
            bg_task.cancel()
            tsnet.stop()
            tunnel.stop()

    app = FastAPI(title="Argo PC Device Controller", version="3.0.0", lifespan=lifespan)
    app.state.db = db
    app.state.hub = hub
    app.state.tunnel = tunnel
    app.state.tsnet = tsnet

    def get_current_user(authorization: str | None = Header(default=None), token: str | None = Query(default=None)) -> dict[str, Any]:
        raw_token = ""
        if authorization and authorization.lower().startswith("bearer "):
            raw_token = authorization.split(" ", 1)[1].strip()
        elif token:
            raw_token = token.strip()
        if not raw_token:
            raise HTTPException(status_code=401, detail="Missing bearer token")
        payload = verify_token(raw_token)
        if not payload or payload.get("role") != "user":
            raise HTTPException(status_code=401, detail="Invalid or expired token")
        user = db.get_user_by_id(str(payload.get("sub") or ""))
        if not user:
            raise HTTPException(status_code=401, detail="User no longer exists")
        return user

    def _authenticate_device(authorization: str | None, token: str | None) -> dict[str, Any]:
        raw = ""
        if authorization and authorization.lower().startswith("bearer "):
            raw = authorization.split(" ", 1)[1].strip()
        elif token:
            raw = token.strip()
        payload = verify_token(raw)
        if not payload or payload.get("role") != "device":
            raise HTTPException(status_code=401, detail="Unauthorized device token")
        device = db.get_device(str(payload.get("sub") or ""))
        if not device or device["owner_id"] != payload.get("owner_id") or device["token_version"] != payload.get("tv"):
            raise HTTPException(status_code=403, detail="Device revoked or unknown")
        return device

    transfers_dir = get_data_dir() / "transfers"
    outbox_dir = get_data_dir() / "outbox"
    transfers_dir.mkdir(parents=True, exist_ok=True)
    outbox_dir.mkdir(parents=True, exist_ok=True)
    transfer_registry: dict[str, dict[str, Any]] = {}
    outbox_registry: dict[str, dict[str, Any]] = {}

    @app.get("/")
    def index() -> FileResponse:
        return FileResponse(
            STATIC_DIR / "index.html",
            headers={
                "Cache-Control": "no-store, no-cache, must-revalidate, max-age=0",
                "Pragma": "no-cache",
            },
        )

    @app.middleware("http")
    async def no_stale_static_cache(request: Request, call_next):
        response = await call_next(request)
        path = request.url.path
        if path == "/" or (path.startswith("/static/") and path.endswith((".js", ".css", ".html"))):
            response.headers["Cache-Control"] = "no-store, no-cache, must-revalidate, max-age=0"
            response.headers["Pragma"] = "no-cache"
        return response

    @app.get("/favicon.ico")
    def favicon() -> FileResponse:
        ico = STATIC_DIR / "fleetpulse.ico"
        if ico.exists():
            return FileResponse(ico)
        raise HTTPException(status_code=404)

    app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")

    def _effective_server_url() -> str:
        if tsnet.url:
            return tsnet.url.rstrip("/")
        settings = load_settings()
        saved = str(settings.get("public_url") or "").strip().rstrip("/")
        if saved:
            return saved
        if tunnel.public_url:
            return tunnel.public_url.rstrip("/")
        return f"http://{get_local_ips()[0]}:{settings.get('port', 8765)}"

    @app.get("/api/health")
    def health() -> dict[str, Any]:
        return {
            "status": "ok",
            "online_devices": len(hub.device_sockets),
            "tunnel": tunnel.status(),
        }

    @app.get("/api/setup/status")
    def setup_status() -> dict[str, Any]:
        settings = load_settings()
        port = settings.get("port", 8765)
        ips = get_local_ips()
        return {
            "has_users": db.count_users() > 0,
            "local_urls": [f"http://{ip}:{port}" for ip in ips],
            "public_url": _effective_server_url(),
            "tunnel": tunnel.status(),
            "location_interval_sec": settings.get("location_interval_sec", 10),
        }

    # Security helpers: local-only detection + sliding-window rate limiting
    _rate_lock = threading.Lock()
    _rate_buckets: dict[str, list[float]] = {}

    def _client_ip(request: Request) -> str:
        cf_ip = (request.headers.get("cf-connecting-ip") or "").strip()
        if cf_ip:
            return cf_ip
        xff = (request.headers.get("x-forwarded-for") or "").strip()
        if xff:
            return xff.split(",", 1)[0].strip()
        return (request.client.host if request.client else "unknown").strip().lower()

    def _check_rate_limit(key: str, limit: int, window_sec: float) -> None:
        now = time.monotonic()
        cutoff = now - window_sec
        with _rate_lock:
            hits = [t for t in _rate_buckets.get(key, []) if t > cutoff]
            if len(hits) >= limit:
                retry_after = max(1, int(hits[0] + window_sec - now))
                _rate_buckets[key] = hits
                raise HTTPException(
                    status_code=429,
                    detail=f"Too many failed attempts. Try again in {retry_after}s.",
                    headers={"Retry-After": str(retry_after)},
                )
            _rate_buckets[key] = hits

    def _record_rate_failure(key: str, window_sec: float) -> None:
        now = time.monotonic()
        cutoff = now - window_sec
        with _rate_lock:
            hits = [t for t in _rate_buckets.get(key, []) if t > cutoff]
            hits.append(now)
            _rate_buckets[key] = hits

    def _clear_rate_limit(key: str) -> None:
        with _rate_lock:
            _rate_buckets.pop(key, None)

    def _is_local_request(request: Request) -> bool:
        proxy_headers = ("cf-connecting-ip", "cf-ray", "x-forwarded-for", "x-real-ip", "forwarded")
        if any(request.headers.get(h) for h in proxy_headers):
            return False
        host = (request.client.host if request.client else "").strip().lower()
        return host in ("127.0.0.1", "::1", "localhost", "::ffff:127.0.0.1")

    @app.post("/api/auth/register")
    def register(req: RegisterRequest, request: Request) -> dict[str, Any]:
        if not _is_local_request(request):
            raise HTTPException(status_code=403, detail="Account registration is restricted to the local PC")
        if db.get_user_by_email(req.email):
            raise HTTPException(status_code=409, detail="Email is already registered")
        user = db.create_user(req.email, req.name, hash_password(req.password))
        token = create_token({"sub": user["id"], "email": user["email"], "role": "user"}, expires_in_sec=30 * 86400)
        port = load_settings().get("port", 8765)
        return {
            "token": token,
            "user": user,
            "discovery_secret": user.get("discovery_secret", ""),
            "public_url": _effective_server_url(),
            "local_urls": [f"http://{ip}:{port}" for ip in get_local_ips()],
        }

    @app.post("/api/auth/login")
    def login(req: LoginRequest, request: Request) -> dict[str, Any]:
        ip = _client_ip(request)
        rk = f"login:{ip}"
        _check_rate_limit(rk, limit=8, window_sec=300)
        user = db.get_user_by_email(req.email)
        if not user or not verify_password(req.password, user["password_hash"]):
            _record_rate_failure(rk, window_sec=300)
            raise HTTPException(status_code=401, detail="Invalid email or password")
        _clear_rate_limit(rk)
        safe_user = {
            "id": user["id"],
            "email": user["email"],
            "name": user["name"],
            "created_at": user["created_at"],
        }
        token = create_token({"sub": user["id"], "email": user["email"], "role": "user"}, expires_in_sec=30 * 86400)
        port = load_settings().get("port", 8765)
        return {
            "token": token,
            "user": safe_user,
            "discovery_secret": user.get("discovery_secret", ""),
            "public_url": _effective_server_url(),
            "local_urls": [f"http://{ip}:{port}" for ip in get_local_ips()],
        }

    @app.post("/api/auth/set-credentials")
    def set_credentials(req: RegisterRequest, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        updated = db.update_user_credentials(user["id"], req.email, req.name, hash_password(req.password))
        if not updated:
            raise HTTPException(status_code=409, detail="Email is already in use by another account")
        token = create_token({"sub": updated["id"], "email": updated["email"], "role": "user"}, expires_in_sec=30 * 86400)
        return {"ok": True, "token": token, "user": updated}

    @app.get("/api/auth/session")
    def local_session(request: Request) -> dict[str, Any]:
        """Auto-issue operator session for direct local PC access (blocked over public tunnels)."""
        if not _is_local_request(request):
            raise HTTPException(status_code=403, detail="Auto-session is restricted to the local PC")
        user = db.get_first_user()
        if not user:
            user = db.create_user(
                "operator@fleetpulse.local",
                "Local Operator",
                hash_password(secrets.token_urlsafe(24)),
            )
        token = create_token({"sub": user["id"], "email": user["email"], "role": "user"}, expires_in_sec=30 * 86400)
        safe_user = {
            "id": user["id"],
            "email": user["email"],
            "name": user["name"],
            "created_at": user["created_at"],
        }
        return {"token": token, "user": safe_user}

    APP_VERSION = "4.0.0"
    APP_CREATOR = "Pramod Kumar Kohli (Ronnie)"
    APP_CHANGELOG = [
        {
            "version": "4.0.0",
            "date": "2026-12-20",
            "title": "All 6 Major Upgrades: Live Viewfinder, Ctrl+K, Fleet Wall, Calls/Reply, Geofences/Lost Mode & Storage Analyzer",
            "items": [
                "Option 1 — Live Camera Viewfinder: real-time Camera2 preview stream inside Screen tab with lens switcher, 1×–8× zoom slider, flash/torch toggle, and mirror flip.",
                "Option 2 — Global Ctrl+K Command Palette & Smart Automations: instant keyboard launcher for tabs/apps/actions + persistent battery/geofence IF→THEN rules.",
                "Option 3 — Multi-Device Fleet Wall & Drag-and-Drop Sync: side-by-side device cards, full-window drag-and-drop file/APK push to one or all phones, and Sync Clipboard to All.",
                "Option 4 — Calls, Contacts, Direct WhatsApp Reply, OTP Copy & Voice Transcripts: real Call Log, Contact dialer, Android RemoteInput reply, smart OTP detection, and Whisper-ready transcript panel.",
                "Option 5 — Location Timeline Playback, Geofences & Lost-Phone Mode: route playback scrubber (1×/2×/4×), Home/Office radius enter/exit alerts, and one-click Lost Mode.",
                "Option 6 — Real 24h Battery Curve, Storage Analyzer & APK/SMS/Contacts Backup: SQLite telemetry history graph, category breakdown + largest files offload, APK export, persistent Recent Captures, and Open Folder buttons.",
            ],
        },
        {
            "version": "3.5.0",
            "date": "2026-12-20",
            "title": "Voice & Screen Recorders, Camera Selector, Custom Save Folder, Reverse Geocoding & Memory Boost",
            "items": [
                "Added live Reverse Geocoding on Location tab (Place/City, Country, PIN/Postal) with expandable More Details (Suburb, Road, District, State, Full Address, Altitude, Heading).",
                "Added native Android AudioCaptureService (AAC .m4a, No Limit or timed) and real ADB screenrecord Screen Recorder with inline Video & Audio playback + Recent Captures list.",
                "Added CameraManager lens discovery showing all available back/front lenses (Main, Ultra-Wide, Telephoto, Front with focal/aperture/MP) for Photo and Video selection; fixed No Limit (0s) video recording.",
                "Added Custom Save Folder setting with native Windows Browse dialog and automatic subfolder organization (Photos / Videos / Voice / Screen).",
                "Added Wireless IP & Port panel beneath Quick Actions, Free/Clear Memory button, richer Android build/display/hardware diagnostics, and faster instant WS reconnect.",
            ],
        },
        {
            "version": "3.4.0",
            "date": "2026-12-20",
            "title": "Warm Alabaster Soft-Clay UI Redesign (PC & Android)",
            "items": [
                "Redesigned Argo PC & Android companion UI in Warm Alabaster (#F4F2EC), putty-stone cards (#EFECE5), raised linen highlights (#FAF8F4), espresso ink (#252420), and restrained terracotta dot accents (#D46B43).",
                "Added floating bottom capsule navigation dock with monochrome icons, spring-sliding active pill, and centered terracotta dot indicator.",
                "Added smooth charcoal curve graphic inside the Battery Health dashboard tile and chunky recessed clay pill toggle switches.",
                "Unified Dark Mode to warm charcoal tones and set Clay Terracotta as default palette while keeping all dynamic color themes available.",
                "Fixed dock indicator alignment, duplicate light-mode shadow cascade, and stale Android copy.",
            ],
        },
        {
            "version": "3.3.0",
            "date": "2026-12-20",
            "title": "Full Call Controls, Audit Fixes, Direct Media Download & Keyboard Shortcuts",
            "items": [
                "Added complete Call Controls: Answer Call, End Call, Speakerphone ON/OFF, Mute Mic ON/OFF, and live Call State badge (Idle / Ringing / In Call).",
                "Added ANSWER_PHONE_CALLS & MODIFY_AUDIO_SETTINGS permissions with ADB KEYCODE_ENDCALL / KEYCODE_CALL + Accessibility hangup fallback.",
                "Added persistent disk fallback for /api/transfers so captured photos & videos remain downloadable even after PC restart.",
                "Added missing psutil & pystray to requirements.txt and fixed scripts/start_pc_app.bat to use pythonw.exe / py -3 directly.",
                "Added direct Download button on every Photo/Video gallery card and quick keyboard shortcuts (Alt+L Lock, Alt+U Unlock, Alt+E End Call, Alt+S Stop All, Alt+G Location).",
            ],
        },
        {
            "version": "3.2.0",
            "date": "2026-12-20",
            "title": "Action Fixes, Screen+Camera Hub, 3D Satellite Map, 10 Themes & Font Sizes",
            "items": [
                "Fixed Launch App, Phone Call, and Open URL (uses default browser) via instant ADB am start + SYSTEM_ALERT_WINDOW grant for 4G/5G.",
                "Upgraded remote unlock on Mobile Internet with longer wake timing, broader digit/desc matching, and keypad coordinate fallback.",
                "Moved Remote Camera into the dedicated Screen tab alongside Live Mirror & useful Screen controls.",
                "Added 3D / Satellite / Street Map switcher on Live Location (Esri World Imagery Satellite + Topo 3D + OSM Street).",
                "Added Photos & Videos resolution badges, Grid Size selector, Sort & Filter options.",
                "Added live in-app Android Device Settings controls (Wi-Fi, Bluetooth, Brightness, Timeout, Font Scale, Auto-Rotate, Animation Speed).",
                "Added Font Size selector + 10 vibrant multi-color Material 3 Expressive themes + calm frosted animated notifications.",
                "Right-aligned Load Everything, Stop Action, Rename, and Unpair; tightened Dashboard layout spacing.",
            ],
        },
        {
            "version": "3.1.0",
            "date": "2026-12-20",
            "title": "Live In-App Android Device Settings Editor",
            "items": [
                "Added full live Android Device Settings panel right inside the Argo Windows app (no need to touch the phone).",
                "Toggle Wi-Fi, Bluetooth, Mobile Data, Airplane Mode, GPS, Developer Mode, Wireless Debugging, Auto Brightness, Auto Rotate, and Auto Time live.",
                "Adjust Screen Brightness slider, Screen Timeout, Font Scale, and Animation Speed directly from Windows.",
                "Single-command ADB settings fetch (GET/PUT /api/devices/{id}/system-settings) with telemetry fallback when ADB is offline.",
            ],
        },
        {
            "version": "3.0.0",
            "date": "2026-12-20",
            "title": "Argo Rebrand, Google Material 3 Expressive, Themes, Fonts & Android Redesign",
            "items": [
                "Renamed PC Controller, Desktop shortcut, Tray icon, and Android app to Argo with new Orbital A logo (+ 8 logo choices).",
                "Upgraded both PC Controller and Android app to Google Material 3 Expressive (24px tonal containers, vibrant dynamic colors, pill controls).",
                "Added Font Picker (Google Sans / Plus Jakarta Sans, Inter, Outfit, DM Sans, Roboto, JetBrains Mono) + 6 Dynamic Multi-Color Themes + Dark/Light Mode in Settings.",
                "After Unlock now automatically opens the Android Home Screen (ADB KEYCODE_HOME + Accessibility GLOBAL_ACTION_HOME).",
                "Removed left-side checkbox next to device names for a cleaner sidebar list.",
                "Fixed Device System Settings opener with instant ADB am start fallback (works reliably on Xiaomi HyperOS).",
                "Added smooth click-to-expand animated accordions on Changelog, Mobile Info, Permissions, and System Logs.",
            ],
        },
        {
            "version": "2.2.0",
            "date": "2026-12-20",
            "title": "Social/WhatsApp Inbox, APK Installer, SMS Actions, Device & APK Settings",
            "items": [
                "Fixed search icon overlapping placeholder text (CSS specificity override) and audited all input/badge/row overlaps.",
                "Added WhatsApp & Social App Messages inbox (Telegram, Instagram, Messenger, Signal, Snapchat, Gmail, etc.) with real-time live streaming.",
                "Added SMS checkboxes, Select All, Mark Read, Mark All Read, Delete Selected, and Delete All (with ADB fallback when attached).",
                "Added Push Missing Permissions alongside Push All Permissions.",
                "Added one-click Load Everything button on Dashboard plus continuous realtime sync.",
                "Added remote APK Installer (upload & silent install via ADB or push to phone) and dedicated Device & APK Settings tab.",
                "Upgraded button & search focus animations with crisp spring feedback.",
            ],
        },
        {
            "version": "2.1.0",
            "date": "2026-12-20",
            "title": "Live Animated Device Card, Dedicated Screen Tab, SMS Table & App Icons",
            "items": [
                "Moved Live Screen Mirror to its own dedicated Screen tab and replaced Dashboard hero with a live animated mobile device showcase.",
                "Replaced Dashboard Quick Controls with rich Mobile Info & Specs (Battery health/temp/voltage, SIM carriers, Storage, RAM, Android/SDK, Security Patch, Uptime, GPS/Developer/Wireless ADB states).",
                "Upgraded Left Sidebar Quick Actions with live toggles: Lock/Unlock, GPS ON/OFF, Ring ON/OFF, Vibrate ON/OFF, Developer Mode ON/OFF, and Wireless Debugging ON/OFF.",
                "Redesigned Messages page into a clean Seen/Unread status table with All / Unread / Read filter pills and unread badge count.",
                "Upgraded Installed Apps Launcher to display real Android app icons, app name, and package subtext with one-click Open.",
            ],
        },
        {
            "version": "2.0.2",
            "date": "2026-12-20",
            "title": "Saved Passcode Unlock, Action Stop Button & Overlap Fixes",
            "items": [
                "Added per-device Saved Passcode storage (masked, redacted from audit logs) and one-click Unlock Phone via ADB + Accessibility.",
                "Added prominent Stop Action button to immediately stop ringing, screen streaming, video recording, and torch.",
                "Fixed header, segmented tab bar, phone bezel placeholder, device row, and list row overlapping across window sizes.",
            ],
        },
        {
            "version": "2.0.1",
            "date": "2026-12-20",
            "title": "Live GPS Interval Selector (1s / 5s / 10s / Custom) & Stop Tracking",
            "items": [
                "Added instant Live Location interval pills: 1s, 5s, 10s, and Custom (1–3600s) right inside the Live Location page.",
                "Added one-click Stop Tracking / Start Tracking control persisted on both Android Agent and PC Controller.",
                "Relaxed minimum GPS update interval from 3s to 1s across Android AgentPrefs, LocationTracker, and FastAPI settings.",
                "Added live tracking state and current interval telemetry badges (location_tracking & location_interval_sec).",
            ],
        },
        {
            "version": "2.0.0",
            "date": "2026-12-20",
            "title": "Apple Porcelain Daylight Redesign & D-argo Rebrand",
            "items": [
                "Complete UI/UX overhaul to Option 02 — Apple Porcelain Daylight with 120fps GPU-composited motion & smooth scrolling.",
                "Clean dedicated pages: Dashboard (useful daily controls only), Live Location, Photos & Files, Messages, Permissions, and Settings.",
                "New Apple Photos–style Media Gallery with full-screen Photo & Video Lightbox Preview and one-click Download to PC.",
                "Added Remote Permission Push endpoint with ADB auto-grant fallback (runtime permissions + system GPS switch).",
                "Fixed Live GPS diagnostics: detects when Android system location_mode is OFF and upgrades LocationTracker to Fused + getCurrentLocation.",
                "Added dedicated Settings page featuring creator credits (Pramod Kumar Kohli / Ronnie), version info, changelog, and live activity log viewer.",
                "Removed PC sign-in screen via localhost-only auto-session (Cloudflare Tunnel requests remain blocked with HTTP 403).",
                "Renamed desktop app, window, tray, and Desktop shortcut to D-argo.",
            ],
        },
        {
            "version": "1.0.0",
            "date": "2026-12-10",
            "title": "Initial Multi-Device Fleet Controller Release",
            "items": [
                "FastAPI + WebSocket real-time relay server wrapped in pywebview with Windows tray support.",
                "One-time QR & 6-digit pairing over Wi-Fi and automatic Cloudflare Tunnel (4G/5G).",
                "Encrypted ntfy.sh endpoint auto-discovery and SQLite persistence for devices, GPS trails, and command logs.",
                "Remote touch/swipe/keys, Accessibility UI tree, MediaProjection screen mirror, SMS, Camera, File Manager, and Device Admin/Owner MDM.",
            ],
        },
    ]

    def _find_adb() -> str | None:
        env_adb = shutil.which("adb")
        if env_adb:
            return env_adb
        candidates = [
            Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "platform-tools" / "adb.exe",
            Path(r"C:\platform-tools\adb.exe"),
        ]
        for c in candidates:
            if c.exists():
                return str(c)
        return None

    def _run_adb(adb_exe: str, args: list[str], timeout: float = 6.0) -> tuple[int, str]:
        try:
            res = subprocess.run(
                [adb_exe, *args],
                capture_output=True,
                text=True,
                timeout=timeout,
                creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
            )
            return res.returncode, (res.stdout + res.stderr).strip()
        except Exception as exc:
            return 1, str(exc)

    @app.get("/api/app/info")
    def app_info(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        log_path = get_data_dir() / "desktop.log"
        log_lines: list[str] = []
        if log_path.exists():
            try:
                raw_lines = log_path.read_text(encoding="utf-8", errors="replace").splitlines()
                log_lines = raw_lines[-120:]
            except Exception:
                log_lines = []
        return {
            "name": "Argo",
            "version": APP_VERSION,
            "creator": APP_CREATOR,
            "platform": "Windows PC Controller + Android Companion Agent",
            "changelog": APP_CHANGELOG,
            "adb_available": _find_adb() is not None,
            "logs": log_lines,
        }

    @app.post("/api/devices/{device_id}/permissions/push")
    async def push_device_permissions(
        device_id: str,
        payload: dict[str, Any] | None = None,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        body = payload or {}
        perm_key = str(body.get("permission") or "all").strip().lower()
        only_missing = bool(body.get("only_missing", False))
        caps = device.get("capabilities") or {}
        if isinstance(caps, str):
            try:
                caps = json.loads(caps)
            except Exception:
                caps = {}
        enable_gps = bool(body.get("enable_gps", perm_key in ("all", "location", "gps") and (not only_missing or not caps.get("gps_enabled"))))

        pkg = "com.fleet.controller"
        results: list[dict[str, Any]] = []
        adb_exe = _find_adb()
        adb_serial: str | None = None

        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if adb_exe and adb_serial:
            grant_map = {
                "location": [
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION",
                    "android.permission.ACCESS_BACKGROUND_LOCATION",
                ],
                "sms": [
                    "android.permission.READ_SMS",
                    "android.permission.SEND_SMS",
                    "android.permission.READ_CONTACTS",
                ],
                "media": [
                    "android.permission.READ_MEDIA_IMAGES",
                    "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_AUDIO",
                    "android.permission.READ_EXTERNAL_STORAGE",
                ],
                "camera": [
                    "android.permission.CAMERA",
                    "android.permission.RECORD_AUDIO",
                ],
                "notifications": [
                    "android.permission.POST_NOTIFICATIONS",
                ],
            }
            keys_to_grant = list(grant_map.keys()) if perm_key == "all" else ([perm_key] if perm_key in grant_map else [])
            if only_missing and perm_key == "all":
                keys_to_grant = [k for k in keys_to_grant if not caps.get(k)]
            for k in keys_to_grant:
                for p in grant_map[k]:
                    rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "pm", "grant", pkg, p])
                    results.append({"permission": p, "ok": rc == 0, "via": "adb", "detail": msg or "granted"})

            if perm_key in ("all", "all_files") and (not only_missing or not caps.get("all_files")):
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "appops", "set", pkg, "MANAGE_EXTERNAL_STORAGE", "allow"])
                results.append({"permission": "MANAGE_EXTERNAL_STORAGE", "ok": rc == 0, "via": "adb", "detail": msg or "allowed"})

            # Always grant background launch + secure settings so apps/calls/URLs/toggles work on 4G/5G too
            if perm_key in ("all", "overlay", "system"):
                rc_ov, msg_ov = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow"])
                results.append({"permission": "SYSTEM_ALERT_WINDOW (Background Launch)", "ok": rc_ov == 0, "via": "adb", "detail": msg_ov or "allowed"})
                rc_ws, msg_ws = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "pm", "grant", pkg, "android.permission.WRITE_SECURE_SETTINGS"])
                results.append({"permission": "WRITE_SECURE_SETTINGS", "ok": rc_ws == 0, "via": "adb", "detail": msg_ws or "granted"})
                rc_ps, msg_ps = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "pm", "grant", pkg, "android.permission.READ_PHONE_STATE"])
                results.append({"permission": "READ_PHONE_STATE (SIM Info)", "ok": rc_ps == 0, "via": "adb", "detail": msg_ps or "granted"})
                rc_ac, msg_ac = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "pm", "grant", pkg, "android.permission.ANSWER_PHONE_CALLS"])
                results.append({"permission": "ANSWER_PHONE_CALLS (End/Answer Call)", "ok": rc_ac == 0, "via": "adb", "detail": msg_ac or "granted"})

            if perm_key in ("all", "battery", "battery_exempt") and (not only_missing or not caps.get("battery_exempt")):
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "dumpsys", "deviceidle", "whitelist", f"+{pkg}"])
                results.append({"permission": "BATTERY_EXEMPT", "ok": rc == 0, "via": "adb", "detail": msg or "whitelisted"})

            if perm_key in ("all", "accessibility") and (not only_missing or not caps.get("accessibility")):
                rc, msg = await asyncio.to_thread(
                    _run_adb,
                    adb_exe,
                    ["-s", adb_serial, "shell", "settings", "put", "secure", "enabled_accessibility_services", f"{pkg}/{pkg}.service.RemoteAccessibilityService"],
                )
                await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "settings", "put", "secure", "accessibility_enabled", "1"])
                results.append({"permission": "ACCESSIBILITY_SERVICE", "ok": rc == 0, "via": "adb", "detail": msg or "enabled"})

            if perm_key in ("all", "notifications") and (not only_missing or not caps.get("notifications")):
                rc, msg = await asyncio.to_thread(
                    _run_adb,
                    adb_exe,
                    ["-s", adb_serial, "shell", "settings", "put", "secure", "enabled_notification_listeners", f"{pkg}/{pkg}.service.AgentNotificationService"],
                )
                results.append({"permission": "NOTIFICATION_LISTENER", "ok": rc == 0, "via": "adb", "detail": msg or "enabled"})

            if enable_gps:
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "settings", "put", "secure", "location_mode", "3"])
                results.append({"permission": "SYSTEM_LOCATION_GPS", "ok": rc == 0, "via": "adb", "detail": msg or "location_mode=3 (High Accuracy)"})

            # Always push a fresh telemetry + GPS check after granting
            await hub.send_command(owner_id=user["id"], device_id=device_id, command="get_location", params={}, await_ack=False)
        else:
            # No ADB attached — ask the Android agent directly to open its permission setup prompt
            ws_res = await hub.send_command(
                owner_id=user["id"],
                device_id=device_id,
                command="open_permissions",
                params={"permission": perm_key, "enable_gps": enable_gps},
                await_ack=False,
            )
            results.append({
                "permission": perm_key,
                "ok": bool(ws_res.get("ok")),
                "via": "agent_prompt",
                "detail": "Sent permission setup prompt to phone (connect ADB for silent auto-grant)" if ws_res.get("ok") else str(ws_res.get("error", "Device offline")),
            })

        return {
            "ok": any(r["ok"] for r in results) or bool(adb_serial),
            "adb_serial": adb_serial,
            "mode": "adb" if adb_serial else "prompt",
            "results": results,
        }

    @app.put("/api/devices/{device_id}/passcode")
    def save_device_passcode(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        code = str(payload.get("passcode") or "").strip()
        if not code:
            raise HTTPException(status_code=400, detail="Passcode cannot be empty")
        if len(code) > 64:
            raise HTTPException(status_code=400, detail="Passcode too long")
        if not db.set_device_passcode(user["id"], device_id, code):
            raise HTTPException(status_code=404, detail="Device not found")
        return {"ok": True, "has_passcode": True}

    @app.delete("/api/devices/{device_id}/passcode")
    def clear_device_passcode(
        device_id: str,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        if not db.set_device_passcode(user["id"], device_id, ""):
            raise HTTPException(status_code=404, detail="Device not found")
        return {"ok": True, "has_passcode": False}

    @app.post("/api/devices/{device_id}/unlock")
    async def unlock_device(
        device_id: str,
        payload: dict[str, Any] | None = None,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        body = payload or {}
        passcode = str(body.get("passcode") or "").strip() or db.get_device_passcode(user["id"], device_id)
        if not passcode:
            raise HTTPException(status_code=400, detail="No passcode saved for this device")

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if adb_exe and adb_serial:
            # Wake screen, dismiss non-secure keyguard, swipe up to reveal lock input
            await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP"])
            await asyncio.sleep(0.35)
            await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "wm", "dismiss-keyguard"])
            rc_sz, out_sz = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "wm", "size"])
            sw, sh = 1080, 2400
            m_sz = re.search(r"(\d+)\s*x\s*(\d+)", out_sz or "")
            if rc_sz == 0 and m_sz:
                sw, sh = int(m_sz.group(1)), int(m_sz.group(2))
            await asyncio.to_thread(
                _run_adb, adb_exe,
                ["-s", adb_serial, "shell", "input", "swipe", str(sw // 2), str(int(sh * 0.82)), str(sw // 2), str(int(sh * 0.22)), "240"],
            )
            await asyncio.sleep(0.5)

            if passcode.startswith("pattern:"):
                dots = [int(x) for x in re.findall(r"[1-9]", passcode.split(":", 1)[1])]
                if len(dots) < 4:
                    raise HTTPException(status_code=400, detail="Pattern must connect at least 4 dots")
                col_r = (0.22, 0.50, 0.78)
                row_r = (0.57, 0.69, 0.81)
                pts = [(int(sw * col_r[(d - 1) % 3]), int(sh * row_r[(d - 1) // 3])) for d in dots]
                # Single continuous DOWN -> interpolated MOVE -> UP shell gesture
                cmds = [f"input motionevent DOWN {pts[0][0]} {pts[0][1]}"]
                for i in range(1, len(pts)):
                    x0, y0 = pts[i - 1]
                    x1, y1 = pts[i]
                    for step in (0.33, 0.66, 1.0):
                        mx = int(x0 + (x1 - x0) * step)
                        my = int(y0 + (y1 - y0) * step)
                        cmds.append(f"input motionevent MOVE {mx} {my}")
                cmds.append(f"input motionevent UP {pts[-1][0]} {pts[-1][1]}")
                script = "; ".join(cmds)
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", script], 12.0)
                await asyncio.sleep(0.65)
                await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "keyevent", "KEYCODE_HOME"])
                db.add_audit_log(user["id"], device_id, "unlock", {"pattern": "***", "via": "adb"}, "ok" if rc == 0 else "failed")
                return {"ok": rc == 0, "via": "adb", "adb_serial": adb_serial, "detail": msg or "Pattern unlocked & opened Home screen via ADB"}

            safe_text = passcode.replace(" ", "%s")
            await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "text", safe_text])
            await asyncio.sleep(0.15)
            rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "keyevent", "KEYCODE_ENTER"])
            await asyncio.sleep(0.55)
            await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "keyevent", "KEYCODE_HOME"])
            db.add_audit_log(user["id"], device_id, "unlock", {"passcode": "***", "via": "adb"}, "ok" if rc == 0 else "failed")
            return {"ok": rc == 0, "via": "adb", "adb_serial": adb_serial, "detail": msg or "Unlocked & opened Home screen via ADB"}

        res = await hub.send_command(
            owner_id=user["id"],
            device_id=device_id,
            command="unlock",
            params={"passcode": passcode},
            await_ack=False,
        )
        return {"ok": bool(res.get("ok")), "via": "agent", "detail": res.get("error") or "Unlock command sent to phone"}

    @app.post("/api/devices/{device_id}/stop-all")
    async def stop_all_actions(
        device_id: str,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        res = await hub.send_command(
            owner_id=user["id"],
            device_id=device_id,
            command="stop_all",
            params={},
            await_ack=False,
        )
        return {"ok": bool(res.get("ok")), "detail": res.get("error") or "Stop All sent to device"}

    @app.post("/api/devices/{device_id}/toggle")
    async def toggle_device_setting(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        setting = str(payload.get("setting") or "").strip().lower()
        enabled = bool(payload.get("enabled", False))
        if setting not in ("gps", "developer", "wireless_adb", "ring", "vibrate"):
            raise HTTPException(status_code=400, detail="Unsupported toggle setting")

        if setting == "ring":
            res = await hub.send_command(user["id"], device_id, "ring" if enabled else "stop_ring", {}, await_ack=False)
            return {"ok": bool(res.get("ok")), "via": "agent", "setting": setting, "enabled": enabled}

        if setting == "vibrate":
            res = await hub.send_command(
                user["id"],
                device_id,
                "vibrate" if enabled else "stop_vibrate",
                {"duration_ms": 4000} if enabled else {},
                await_ack=False,
            )
            return {"ok": bool(res.get("ok")), "via": "agent", "setting": setting, "enabled": enabled}

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if adb_exe and adb_serial:
            if setting == "gps":
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "settings", "put", "secure", "location_mode", "3" if enabled else "0"])
            elif setting == "developer":
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "settings", "put", "global", "development_settings_enabled", "1" if enabled else "0"])
            else:
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "settings", "put", "global", "adb_wifi_enabled", "1" if enabled else "0"])
            await hub.send_command(user["id"], device_id, "ping", {}, await_ack=False, skip_audit=True)
            return {"ok": rc == 0, "via": "adb", "adb_serial": adb_serial, "setting": setting, "enabled": enabled, "detail": msg}

        res = await hub.send_command(user["id"], device_id, "set_system_toggle", {"setting": setting, "enabled": enabled}, await_ack=False)
        return {"ok": bool(res.get("ok")), "via": "agent", "setting": setting, "enabled": enabled, "detail": res.get("error")}

    @app.post("/api/devices/{device_id}/install-apk")
    async def install_apk_to_device(
        device_id: str,
        file: UploadFile = File(...),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        orig_name = Path(file.filename or "app.apk").name
        if not orig_name.lower().endswith(".apk"):
            raise HTTPException(status_code=400, detail="Only .apk files can be installed")
        safe_name = re.sub(r"[^A-Za-z0-9._\- ]+", "_", orig_name).strip() or "app.apk"
        transfer_id = secrets.token_hex(12)
        dest = outbox_dir / f"{transfer_id}_{safe_name}"
        with open(dest, "wb") as fh:
            shutil.copyfileobj(file.file, fh)

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if adb_exe and adb_serial:
            rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "install", "-r", "-g", str(dest)], 120.0)
            if rc != 0:
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "install", "-r", str(dest)], 120.0)
            db.add_audit_log(user["id"], device_id, "install_apk", {"filename": safe_name, "via": "adb"}, "ok" if rc == 0 else "error")
            return {"ok": rc == 0, "via": "adb", "adb_serial": adb_serial, "filename": safe_name, "detail": msg}

        outbox_registry[transfer_id] = {
            "device_id": device_id,
            "filename": safe_name,
            "path": str(dest),
            "size": dest.stat().st_size,
        }
        res = await hub.send_command(
            owner_id=user["id"],
            device_id=device_id,
            command="download_file",
            params={"transfer_id": transfer_id, "filename": safe_name, "target_dir": "/storage/emulated/0/Download"},
            await_ack=False,
        )
        return {
            "ok": bool(res.get("ok")),
            "via": "download",
            "filename": safe_name,
            "detail": "Uploaded to Download folder (connect ADB for silent auto-install)" if res.get("ok") else str(res.get("error")),
        }

    @app.post("/api/devices/{device_id}/sms/action")
    async def sms_action(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        action = str(payload.get("action") or "").strip().lower()
        ids = [str(x).strip() for x in (payload.get("ids") or []) if str(x).strip().isdigit()]

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if adb_exe and adb_serial:
            if action == "mark_read" and ids:
                for i in ids:
                    await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "content", "update", "--uri", f"content://sms/{i}", "--bind", "read:i:1", "--bind", "seen:i:1"])
                return {"ok": True, "via": "adb", "detail": f"Marked {len(ids)} message(s) read"}
            if action == "mark_all_read":
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "content", "update", "--uri", "content://sms/inbox", "--bind", "read:i:1", "--bind", "seen:i:1", "--where", "read=0"])
                return {"ok": rc == 0, "via": "adb", "detail": msg or "All inbox messages marked read"}
            if action == "delete" and ids:
                for i in ids:
                    await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "content", "delete", "--uri", f"content://sms/{i}"])
                return {"ok": True, "via": "adb", "detail": f"Deleted {len(ids)} message(s)"}
            if action == "delete_all":
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "content", "delete", "--uri", "content://sms"])
                return {"ok": rc == 0, "via": "adb", "detail": msg or "All SMS deleted"}

        cmd_map = {
            "mark_read": ("mark_sms_read", {"ids": ids}),
            "mark_all_read": ("mark_all_sms_read", {}),
            "delete": ("delete_sms", {"ids": ids}),
            "delete_all": ("delete_all_sms", {}),
        }
        if action not in cmd_map:
            raise HTTPException(status_code=400, detail="Unsupported SMS action")
        cmd_name, cmd_params = cmd_map[action]
        res = await hub.send_command(user["id"], device_id, cmd_name, cmd_params, await_ack=False)
        return {"ok": bool(res.get("ok")), "via": "agent", "detail": res.get("error") or f"Sent {cmd_name}"}

    @app.post("/api/devices/{device_id}/open-settings")
    async def open_device_settings(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        section = str(payload.get("section") or "main").strip().lower()
        action_map = {
            "main": "android.settings.SETTINGS",
            "wifi": "android.settings.WIFI_SETTINGS",
            "bluetooth": "android.settings.BLUETOOTH_SETTINGS",
            "display": "android.settings.DISPLAY_SETTINGS",
            "sound": "android.settings.SOUND_SETTINGS",
            "location": "android.settings.LOCATION_SOURCE_SETTINGS",
            "gps": "android.settings.LOCATION_SOURCE_SETTINGS",
            "developer": "android.settings.APPLICATION_DEVELOPMENT_SETTINGS",
            "accessibility": "android.settings.ACCESSIBILITY_SETTINGS",
            "notifications": "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS",
            "battery": "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS",
            "storage": "android.settings.INTERNAL_STORAGE_SETTINGS",
            "apps": "android.settings.APPLICATION_SETTINGS",
        }
        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break
        if adb_exe and adb_serial:
            if section == "app_info":
                rc, msg = await asyncio.to_thread(
                    _run_adb, adb_exe,
                    ["-s", adb_serial, "shell", "am", "start", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", "package:com.fleet.controller"]
                )
            else:
                intent_act = action_map.get(section, "android.settings.SETTINGS")
                rc, msg = await asyncio.to_thread(
                    _run_adb, adb_exe,
                    ["-s", adb_serial, "shell", "am", "start", "-a", intent_act]
                )
            return {"ok": rc == 0, "via": "adb", "adb_serial": adb_serial, "detail": f"Opened {section} settings via ADB" if rc == 0 else msg}
        res = await hub.send_command(user["id"], device_id, "open_system_settings", {"section": section}, await_ack=False)
        return {"ok": bool(res.get("ok")), "via": "agent", "detail": res.get("error") or f"Opening {section} settings"}

    @app.get("/api/devices/{device_id}/system-settings")
    async def get_live_system_settings(
        device_id: str,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        tel = device.get("last_telemetry") or {}
        if isinstance(tel, str):
            try:
                tel = json.loads(tel)
            except Exception:
                tel = {}

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if not (adb_exe and adb_serial):
            return {
                "ok": True,
                "source": "telemetry",
                "adb_serial": None,
                "settings": {
                    "wifi_on": tel.get("network_type") == "Wi-Fi",
                    "gps_enabled": bool(tel.get("gps_enabled", False)),
                    "developer_enabled": bool(tel.get("developer_enabled", False)),
                    "wireless_adb_enabled": bool(tel.get("wireless_adb_enabled", False)),
                },
                "note": "Connect USB or Wireless Debugging (ADB) to read & adjust all live Android system settings.",
            }

        # Single fast shell invocation to fetch every key cleanly
        script = (
            "echo wifi_on=$(settings get global wifi_on);"
            "echo bluetooth_on=$(settings get global bluetooth_on);"
            "echo mobile_data=$(settings get global mobile_data);"
            "echo airplane_mode_on=$(settings get global airplane_mode_on);"
            "echo development_settings_enabled=$(settings get global development_settings_enabled);"
            "echo adb_wifi_enabled=$(settings get global adb_wifi_enabled);"
            "echo auto_time=$(settings get global auto_time);"
            "echo animator_duration_scale=$(settings get global animator_duration_scale);"
            "echo screen_brightness=$(settings get system screen_brightness);"
            "echo screen_brightness_mode=$(settings get system screen_brightness_mode);"
            "echo screen_off_timeout=$(settings get system screen_off_timeout);"
            "echo accelerometer_rotation=$(settings get system accelerometer_rotation);"
            "echo font_scale=$(settings get system font_scale);"
            "echo location_mode=$(settings get secure location_mode);"
            "echo device_name=$(settings get global device_name);"
            "echo android_ver=$(getprop ro.build.version.release);"
            "echo build_id=$(getprop ro.build.display.id)"
        )
        rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", script], 10.0)
        kv: dict[str, str] = {}
        for line in out.splitlines():
            if "=" in line:
                k, v = line.split("=", 1)
                val = v.strip()
                kv[k.strip()] = "" if val == "null" else val

        def _as_bool(k: str) -> bool:
            return kv.get(k, "0") not in ("0", "", "false")

        def _as_int(k: str, default: int) -> int:
            try:
                return int(float(kv.get(k, "")))
            except Exception:
                return default

        def _as_float(k: str, default: float) -> float:
            try:
                return float(kv.get(k, ""))
            except Exception:
                return default

        return {
            "ok": rc == 0,
            "source": "adb",
            "adb_serial": adb_serial,
            "settings": {
                "wifi_on": _as_bool("wifi_on"),
                "bluetooth_on": _as_bool("bluetooth_on"),
                "mobile_data": _as_bool("mobile_data"),
                "airplane_mode_on": _as_bool("airplane_mode_on"),
                "gps_enabled": _as_int("location_mode", 0) > 0,
                "location_mode": _as_int("location_mode", 0),
                "developer_enabled": _as_bool("development_settings_enabled"),
                "wireless_adb_enabled": _as_bool("adb_wifi_enabled"),
                "auto_time": _as_bool("auto_time"),
                "animator_duration_scale": _as_float("animator_duration_scale", 1.0),
                "screen_brightness": _as_int("screen_brightness", 128),
                "auto_brightness": _as_bool("screen_brightness_mode"),
                "screen_off_timeout": _as_int("screen_off_timeout", 60000),
                "auto_rotate": _as_bool("accelerometer_rotation"),
                "font_scale": _as_float("font_scale", 1.0),
                "device_name": kv.get("device_name") or device.get("name") or "",
                "android_ver": kv.get("android_ver") or device.get("android_version") or "",
                "build_id": kv.get("build_id") or "",
            },
        }

    @app.put("/api/devices/{device_id}/system-settings")
    async def update_live_system_setting(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        key = str(payload.get("key") or "").strip().lower()
        value = payload.get("value")

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if not (adb_exe and adb_serial):
            if key in ("gps", "developer", "wireless_adb"):
                res = await hub.send_command(user["id"], device_id, "set_system_toggle", {"setting": key, "enabled": bool(value)}, await_ack=False)
                return {"ok": bool(res.get("ok")), "via": "agent", "key": key, "value": value, "detail": res.get("error")}
            raise HTTPException(status_code=409, detail="ADB connection required to modify this Android system setting")

        def _b(v: Any) -> str:
            return "1" if bool(v) else "0"

        cmds: list[list[str]] = []
        if key == "wifi":
            cmds.append(["svc", "wifi", "enable" if bool(value) else "disable"])
        elif key == "bluetooth":
            cmds.append(["svc", "bluetooth", "enable" if bool(value) else "disable"])
        elif key == "mobile_data":
            cmds.append(["svc", "data", "enable" if bool(value) else "disable"])
            cmds.append(["settings", "put", "global", "mobile_data", _b(value)])
            cmds.append(["settings", "put", "global", "mobile_data1", _b(value)])
        elif key == "airplane":
            cmds.append(["settings", "put", "global", "airplane_mode_on", _b(value)])
            cmds.append(["am", "broadcast", "-a", "android.intent.action.AIRPLANE_MODE", "--ez", "state", "true" if bool(value) else "false"])
        elif key == "gps":
            cmds.append(["settings", "put", "secure", "location_mode", "3" if bool(value) else "0"])
        elif key == "developer":
            cmds.append(["settings", "put", "global", "development_settings_enabled", _b(value)])
        elif key == "wireless_adb":
            cmds.append(["settings", "put", "global", "adb_wifi_enabled", _b(value)])
        elif key == "auto_time":
            cmds.append(["settings", "put", "global", "auto_time", _b(value)])
        elif key == "auto_brightness":
            cmds.append(["settings", "put", "system", "screen_brightness_mode", _b(value)])
        elif key == "brightness":
            lvl = max(1, min(255, int(value)))
            cmds.append(["settings", "put", "system", "screen_brightness", str(lvl)])
        elif key == "screen_off_timeout":
            ms = max(15000, min(1800000, int(value)))
            cmds.append(["settings", "put", "system", "screen_off_timeout", str(ms)])
        elif key == "auto_rotate":
            cmds.append(["settings", "put", "system", "accelerometer_rotation", _b(value)])
        elif key == "font_scale":
            fs = max(0.85, min(1.5, float(value)))
            cmds.append(["settings", "put", "system", "font_scale", f"{fs:.2f}"])
        elif key == "animator_scale":
            sc = max(0.0, min(2.0, float(value)))
            cmds.append(["settings", "put", "global", "animator_duration_scale", str(sc)])
            cmds.append(["settings", "put", "global", "transition_animation_scale", str(sc)])
            cmds.append(["settings", "put", "global", "window_animation_scale", str(sc)])
        else:
            raise HTTPException(status_code=400, detail=f"Unsupported setting key: {key}")

        last_rc = 0
        last_msg = ""
        for c in cmds:
            rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", *c], 8.0)
            last_rc = rc
            if msg:
                last_msg = msg
        return {"ok": last_rc == 0, "via": "adb", "adb_serial": adb_serial, "key": key, "value": value, "detail": last_msg or f"Updated {key}"}

    @app.post("/api/devices/{device_id}/action")
    async def run_device_action_smart(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        """Run launch_app, dial, or open_url via ADB when available (bypasses HyperOS background block) else agent WS."""
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        action = str(payload.get("action") or "").strip().lower()
        params = payload.get("params") or {}

        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            code, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if code == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break

        if adb_exe and adb_serial:
            if action == "launch_app":
                pkg = str(params.get("package") or "").strip()
                if not pkg:
                    raise HTTPException(status_code=400, detail="Missing package name")
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"])
                return {"ok": rc == 0, "via": "adb", "detail": f"Launched {pkg}" if rc == 0 else msg}
            if action == "dial":
                num = str(params.get("number") or "").strip().replace(" ", "")
                if not num:
                    raise HTTPException(status_code=400, detail="Missing phone number")
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "am", "start", "-a", "android.intent.action.CALL", "-d", f"tel:{num}"])
                if rc != 0:
                    rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "am", "start", "-a", "android.intent.action.DIAL", "-d", f"tel:{num}"])
                return {"ok": rc == 0, "via": "adb", "detail": f"Calling {num}" if rc == 0 else msg}
            if action == "end_call":
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "keyevent", "KEYCODE_ENDCALL"])
                await hub.send_command(user["id"], device_id, "end_call", {}, await_ack=False)
                return {"ok": rc == 0, "via": "adb", "detail": "Call ended" if rc == 0 else msg}
            if action == "answer_call":
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "input", "keyevent", "KEYCODE_CALL"])
                await hub.send_command(user["id"], device_id, "answer_call", {}, await_ack=False)
                return {"ok": rc == 0, "via": "adb", "detail": "Call answered" if rc == 0 else msg}
            if action == "open_url":
                url = str(params.get("url") or "").strip()
                if not url:
                    raise HTTPException(status_code=400, detail="Missing URL")
                if not (url.startswith("http://") or url.startswith("https://")):
                    url = "https://" + url
                rc, msg = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", url])
                return {"ok": rc == 0, "via": "adb", "detail": f"Opened {url} in default browser" if rc == 0 else msg}

        res = await hub.send_command(user["id"], device_id, action, params, await_ack=False)
        return {"ok": bool(res.get("ok")), "via": "agent", "detail": res.get("error") or f"Sent {action} to phone"}

    @app.get("/api/auth/me")
    def auth_me(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        return {"user": user}

    _geo_cache: dict[str, dict[str, Any]] = {}
    _active_screen_recs: dict[str, dict[str, Any]] = {}

    def _auto_save_capture(kind: str, src_path: Path, filename: str) -> str:
        settings = load_settings()
        base = str(settings.get("save_dir") or "").strip()
        if not base:
            base = str(Path.home() / "Downloads" / "Argo")
        subdir_map = {
            "photo_capture": "Photos",
            "video_capture": "Videos",
            "audio_capture": "Voice",
            "screen_record": "Screen",
        }
        if kind not in subdir_map:
            return ""
        try:
            target_dir = Path(base)
            if settings.get("save_subdir_by_type", True):
                target_dir = target_dir / subdir_map[kind]
            target_dir.mkdir(parents=True, exist_ok=True)
            out_path = target_dir / filename
            if out_path.exists():
                stem, suf = out_path.stem, out_path.suffix
                out_path = target_dir / f"{stem}_{int(time.time())}{suf}"
            shutil.copy2(src_path, out_path)
            return str(out_path)
        except OSError:
            return ""

    @app.get("/api/location/reverse")
    async def reverse_geocode(
        lat: float = Query(...),
        lon: float = Query(...),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        key = f"{round(lat, 4)},{round(lon, 4)}"
        if key in _geo_cache:
            return _geo_cache[key]
        import urllib.request
        import urllib.parse

        def _fetch() -> dict[str, Any]:
            url = (
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&addressdetails=1&zoom=18&"
                + urllib.parse.urlencode({"lat": lat, "lon": lon})
            )
            req = urllib.request.Request(url, headers={"User-Agent": "ArgoController/3.4 (desktop)"})
            with urllib.request.urlopen(req, timeout=8) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            addr = data.get("address") or {}
            place = (
                addr.get("city")
                or addr.get("town")
                or addr.get("village")
                or addr.get("municipality")
                or addr.get("county")
                or ""
            )
            result = {
                "place": place,
                "suburb": addr.get("suburb") or addr.get("neighbourhood") or addr.get("quarter") or "",
                "road": addr.get("road") or "",
                "house_number": addr.get("house_number") or "",
                "district": addr.get("state_district") or addr.get("county") or "",
                "state": addr.get("state") or "",
                "country": addr.get("country") or "",
                "country_code": (addr.get("country_code") or "").upper(),
                "postcode": addr.get("postcode") or "",
                "display_name": data.get("display_name") or "",
                "lat": lat,
                "lon": lon,
            }
            return result

        try:
            res = await asyncio.to_thread(_fetch)
            _geo_cache[key] = res
            return res
        except Exception as exc:
            return {"error": str(exc), "place": "", "country": "", "postcode": "", "display_name": ""}

    @app.get("/api/network/adb-devices")
    async def list_connected_adb_devices(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        """List all connected ADB devices with model, Android version, battery, IP, and Argo Agent status."""
        adb_exe = _find_adb()
        if not adb_exe:
            return {"ok": False, "adb_available": False, "devices": []}
        rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices", "-l"], 8.0)
        if rc != 0:
            return {"ok": False, "adb_available": True, "devices": []}

        devices_out: list[dict[str, Any]] = []
        for line in out.splitlines()[1:]:
            parts = line.split()
            if len(parts) < 2 or parts[1] != "device":
                continue
            serial = parts[0]
            model = ""
            for tok in parts[2:]:
                if tok.startswith("model:"):
                    model = tok.split(":", 1)[1].replace("_", " ")
            info_script = (
                "echo ver=$(getprop ro.build.version.release);"
                "echo mfg=$(getprop ro.product.manufacturer);"
                "echo mod=$(getprop ro.product.model);"
                "echo bat=$(dumpsys battery | awk '/level:/{print $2; exit}');"
                "echo ip=$(ip route | awk '/src /{for(i=1;i<=NF;i++) if($i==\"src\") print $(i+1)}' | head -n 1);"
                "echo pkg=$(pm path com.fleet.controller | head -n 1)"
            )
            _, info_txt = await asyncio.to_thread(_run_adb, adb_exe, ["-s", serial, "shell", info_script], 8.0)
            kv: dict[str, str] = {}
            for row in info_txt.splitlines():
                if "=" in row:
                    k, v = row.split("=", 1)
                    kv[k.strip()] = v.strip()
            devices_out.append({
                "serial": serial,
                "model": f"{kv.get('mfg', '')} {kv.get('mod', '')}".strip() or model or serial,
                "android_version": kv.get("ver", ""),
                "battery": kv.get("bat", ""),
                "ip": kv.get("ip", ""),
                "agent_installed": bool(kv.get("pkg", "")),
            })

        apk_path = Path(__file__).resolve().parent.parent.parent / "android-agent" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
        return {
            "ok": True,
            "adb_available": True,
            "apk_available": apk_path.exists(),
            "apk_path": str(apk_path),
            "devices": devices_out,
        }

    @app.post("/api/network/adb-deploy-agent")
    async def adb_deploy_agent_and_permissions(payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        """One-click install Argo APK + silently grant ALL runtime, special, Accessibility, Notification & Admin permissions via ADB."""
        serial = str(payload.get("serial") or "").strip()
        install_apk = bool(payload.get("install_apk", True))
        if not serial or not re.fullmatch(r"[A-Za-z0-9._:\-]+", serial):
            raise HTTPException(status_code=400, detail="Invalid ADB device serial")
        adb_exe = _find_adb()
        if not adb_exe:
            return {"ok": False, "detail": "ADB not found on PC"}

        steps: list[dict[str, Any]] = []
        pkg = "com.fleet.controller"

        if install_apk:
            apk_path = Path(__file__).resolve().parent.parent.parent / "android-agent" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
            if not apk_path.exists():
                return {"ok": False, "detail": f"Agent APK not found at {apk_path}"}
            rc_i, out_i = await asyncio.to_thread(_run_adb, adb_exe, ["-s", serial, "install", "-r", "-g", str(apk_path)], 90.0)
            steps.append({"step": "Install Argo APK (-r -g)", "ok": rc_i == 0, "detail": out_i.strip()[:160]})
            if rc_i != 0:
                return {"ok": False, "detail": f"APK install failed: {out_i.strip()}", "steps": steps}

        # Grant every runtime permission silently
        runtime_perms = [
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.CAMERA",
            "android.permission.RECORD_AUDIO",
            "android.permission.READ_SMS",
            "android.permission.SEND_SMS",
            "android.permission.READ_CONTACTS",
            "android.permission.READ_CALL_LOG",
            "android.permission.CALL_PHONE",
            "android.permission.READ_PHONE_STATE",
            "android.permission.ANSWER_PHONE_CALLS",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.WRITE_SECURE_SETTINGS",
        ]
        perm_cmd = "; ".join(f"pm grant {pkg} {p} 2>/dev/null" for p in runtime_perms)
        await asyncio.to_thread(_run_adb, adb_exe, ["-s", serial, "shell", perm_cmd], 20.0)
        steps.append({"step": "Runtime & Secure Settings permissions", "ok": True, "detail": f"Pushed {len(runtime_perms)} permissions"})

        # AppOps + Battery Exempt + System GPS ON + Accessibility + Notification Listener + Device Admin
        acc_comp = f"{pkg}/com.fleet.controller.service.RemoteAccessibilityService"
        notif_comp = f"{pkg}/com.fleet.controller.service.AgentNotificationService"
        admin_comp = f"{pkg}/com.fleet.controller.service.AgentDeviceAdminReceiver"
        special_script = (
            f"appops set {pkg} MANAGE_EXTERNAL_STORAGE allow 2>/dev/null; "
            f"appops set {pkg} SYSTEM_ALERT_WINDOW allow 2>/dev/null; "
            f"appops set {pkg} RUN_ANY_IN_BACKGROUND allow 2>/dev/null; "
            f"pm revoke {pkg} android.permission.POST_NOTIFICATIONS 2>/dev/null; "
            f"cmd appops set {pkg} POST_NOTIFICATION ignore 2>/dev/null; "
            f"dumpsys deviceidle whitelist +{pkg} 2>/dev/null; "
            "settings put secure location_mode 3; "
            f"CUR_ACC=$(settings get secure enabled_accessibility_services); "
            f"case \"$CUR_ACC\" in *{acc_comp}*) ;; null|'') settings put secure enabled_accessibility_services '{acc_comp}';; *) settings put secure enabled_accessibility_services \"$CUR_ACC:{acc_comp}\";; esac; "
            "settings put secure accessibility_enabled 1; "
            f"CUR_N=$(settings get secure enabled_notification_listeners); "
            f"case \"$CUR_N\" in *{notif_comp}*) ;; null|'') settings put secure enabled_notification_listeners '{notif_comp}';; *) settings put secure enabled_notification_listeners \"$CUR_N:{notif_comp}\";; esac; "
            f"dpm set-active-admin {admin_comp} 2>/dev/null || true"
        )
        rc_s, out_s = await asyncio.to_thread(_run_adb, adb_exe, ["-s", serial, "shell", special_script], 20.0)
        steps.append({"step": "Accessibility, Notifications, All Files, Overlay, Battery & GPS", "ok": rc_s == 0, "detail": out_s.strip()[:160]})

        # Launch Argo Agent automatically
        rc_l, out_l = await asyncio.to_thread(_run_adb, adb_exe, ["-s", serial, "shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"], 10.0)
        steps.append({"step": "Launch Argo Agent", "ok": rc_l == 0, "detail": "Opened Argo on device" if rc_l == 0 else out_l.strip()[:120]})

        return {
            "ok": True,
            "serial": serial,
            "steps": steps,
            "detail": "Argo installed, all permissions silently enabled, and app launched!",
        }

    @app.get("/api/network/lan-scan")
    async def scan_personal_wifi_lan(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        """Discover devices currently connected to the user's personal Wi-Fi LAN (ARP + fast port probe)."""
        import socket as _sock
        from concurrent.futures import ThreadPoolExecutor

        settings = load_settings()
        port = int(settings.get("port", 8765))
        pc_ips = get_local_ips()
        pc_ip = pc_ips[0] if pc_ips else "127.0.0.1"
        prefix = ".".join(pc_ip.split(".")[:3]) if pc_ip.count(".") == 3 else "192.168.1"

        adb_exe = _find_adb()
        adb_connected: set[str] = set()
        if adb_exe:
            rc, aout = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if rc == 0:
                for line in aout.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_connected.add(parts[0])

        def _do_scan() -> list[dict[str, Any]]:
            # Parse Windows ARP table for live LAN neighbors
            arp_map: dict[str, str] = {}
            try:
                proc = subprocess.run(["arp", "-a"], capture_output=True, text=True, timeout=6)
                for line in proc.stdout.splitlines():
                    m = re.search(r"(\d+\.\d+\.\d+\.\d+)\s+([0-9a-fA-F\-:]{17})\s+(\w+)", line)
                    if not m:
                        continue
                    ip, mac, kind = m.group(1), m.group(2).lower().replace("-", ":"), m.group(3).lower()
                    if ip.startswith(prefix + ".") and not ip.endswith(".255") and not ip.endswith(".0") and kind == "dynamic":
                        arp_map[ip] = mac
            except Exception:
                pass

            # Light parallel ping sweep on /24 to refresh ARP for sleeping phones/devices
            def _touch(ip: str) -> None:
                try:
                    with _sock.socket(_sock.AF_INET, _sock.SOCK_STREAM) as s:
                        s.settimeout(0.12)
                        s.connect_ex((ip, 5555))
                except OSError:
                    pass

            if len(arp_map) < 2 and prefix != "127.0.0":
                with ThreadPoolExecutor(max_workers=40) as ex:
                    list(ex.map(_touch, [f"{prefix}.{i}" for i in range(1, 255)]))
                try:
                    proc = subprocess.run(["arp", "-a"], capture_output=True, text=True, timeout=6)
                    for line in proc.stdout.splitlines():
                        m = re.search(r"(\d+\.\d+\.\d+\.\d+)\s+([0-9a-fA-F\-:]{17})\s+(\w+)", line)
                        if m and m.group(1).startswith(prefix + ".") and m.group(3).lower() == "dynamic":
                            arp_map[m.group(1)] = m.group(2).lower().replace("-", ":")
                except Exception:
                    pass

            def _probe_host(item: tuple[str, str]) -> dict[str, Any]:
                ip, mac = item
                hostname = ""
                try:
                    hostname = _sock.gethostbyaddr(ip)[0]
                except OSError:
                    pass
                open_ports: list[int] = []
                for p in (5555, 80, 443, 22, 8765):
                    try:
                        with _sock.socket(_sock.AF_INET, _sock.SOCK_STREAM) as s:
                            s.settimeout(0.22)
                            if s.connect_ex((ip, p)) == 0:
                                open_ports.append(p)
                    except OSError:
                        pass
                role = "This PC" if ip == pc_ip else "Router / Gateway" if ip.endswith(".1") else "Android / ADB" if 5555 in open_ports else "Wi-Fi Device"
                adb_hit = any(ip in ser for ser in adb_connected)
                return {
                    "ip": ip,
                    "mac": mac,
                    "hostname": hostname,
                    "open_ports": open_ports,
                    "role": role,
                    "has_adb_port": 5555 in open_ports,
                    "has_web_ui": 80 in open_ports or 443 in open_ports,
                    "adb_connected": adb_hit,
                }

            with ThreadPoolExecutor(max_workers=20) as ex:
                devices_out = list(ex.map(_probe_host, sorted(arp_map.items(), key=lambda kv: [int(x) for x in kv[0].split(".")])))
            return devices_out

        found = await asyncio.to_thread(_do_scan)
        return {
            "ok": True,
            "pc_ip": pc_ip,
            "subnet": f"{prefix}.0/24",
            "argo_url": f"http://{pc_ip}:{port}",
            "devices": found,
        }

    @app.post("/api/network/adb-connect")
    async def adb_connect_wifi(payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        target = str(payload.get("address") or "").strip()
        if not re.fullmatch(r"\d{1,3}(?:\.\d{1,3}){3}:\d{2,5}", target):
            raise HTTPException(status_code=400, detail="Use IP:PORT format (e.g. 192.168.1.8:5555)")
        adb_exe = _find_adb()
        if not adb_exe:
            return {"ok": False, "detail": "ADB not found on PC"}
        rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["connect", target], 10.0)
        ok = rc == 0 and ("connected to" in out.lower() or "already connected" in out.lower())
        return {"ok": ok, "detail": out.strip() or f"Connect exit {rc}"}

    @app.post("/api/network/adb-pair")
    async def adb_pair_wifi(payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        target = str(payload.get("address") or "").strip()
        code = str(payload.get("code") or "").strip()
        if not re.fullmatch(r"\d{1,3}(?:\.\d{1,3}){3}:\d{2,5}", target):
            raise HTTPException(status_code=400, detail="Use IP:PORT format from Wireless Debugging pairing popup")
        if not re.fullmatch(r"\d{4,8}", code):
            raise HTTPException(status_code=400, detail="Enter the 6-digit pairing code")
        adb_exe = _find_adb()
        if not adb_exe:
            return {"ok": False, "detail": "ADB not found on PC"}
        rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["pair", target, code], 12.0)
        ok = rc == 0 and "successfully paired" in out.lower()
        return {"ok": ok, "detail": out.strip() or f"Pair exit {rc}"}

    @app.post("/api/network/ping")
    async def ping_lan_device(payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        ip = str(payload.get("ip") or "").strip()
        if not re.fullmatch(r"\d{1,3}(?:\.\d{1,3}){3}", ip):
            raise HTTPException(status_code=400, detail="Invalid IPv4 address")

        def _ping() -> tuple[bool, str]:
            proc = subprocess.run(["ping", "-n", "1", "-w", "1200", ip], capture_output=True, text=True, timeout=5)
            m = re.search(r"time[=<](\d+ms)", proc.stdout, re.IGNORECASE)
            if proc.returncode == 0:
                return True, f"Reachable ({m.group(1) if m else '<1ms'})"
            return False, "No reply (device sleeping or firewall blocking ping)"

        ok, detail = await asyncio.to_thread(_ping)
        return {"ok": ok, "ip": ip, "detail": detail}

    @app.get("/api/network/wireless")
    async def get_wireless_info(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        settings = load_settings()
        port = int(settings.get("port", 8765))
        pc_ips = get_local_ips()
        adb_exe = _find_adb()
        adb_serial = ""
        adb_ip = ""
        adb_port = ""
        phone_ip = ""
        if adb_exe:
            rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices", "-l"])
            if rc == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        if ":" in adb_serial and re.match(r"^\d+\.\d+\.\d+\.\d+:\d+$", adb_serial):
                            adb_ip, adb_port = adb_serial.split(":", 1)
                        break
            if adb_serial:
                rc2, route_out = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "ip route"])
                if rc2 == 0:
                    m = re.search(r"src\s+(\d+\.\d+\.\d+\.\d+)", route_out)
                    if m:
                        phone_ip = m.group(1)
                rc3, port_out = await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "getprop service.adb.tcp.port"])
                if rc3 == 0 and port_out.strip().isdigit() and int(port_out.strip()) > 0 and not adb_port:
                    adb_port = port_out.strip()
        return {
            "pc_ip": pc_ips[0] if pc_ips else "127.0.0.1",
            "pc_port": port,
            "pc_url": f"http://{pc_ips[0] if pc_ips else '127.0.0.1'}:{port}",
            "adb_serial": adb_serial,
            "adb_ip": adb_ip or phone_ip,
            "adb_port": adb_port,
            "phone_ip": phone_ip,
        }

    @app.post("/api/settings/open-folder")
    def open_save_folder(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        settings = load_settings()
        target = Path(str(settings.get("save_dir") or (Path.home() / "Downloads" / "Argo")))
        target.mkdir(parents=True, exist_ok=True)
        try:
            if os.name == "nt":
                os.startfile(str(target))  # type: ignore[attr-defined]
            return {"ok": True, "path": str(target)}
        except Exception as exc:
            return {"ok": False, "detail": str(exc), "path": str(target)}

    @app.get("/api/devices/{device_id}/battery-history")
    def get_battery_history(device_id: str, hours: int = Query(default=24, ge=1, le=168), user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        return {"points": db.get_telemetry_history(device_id, hours=hours)}

    @app.get("/api/saved-media/{folder}/{filename}")
    def serve_saved_media(
        folder: str,
        filename: str,
        download: bool = Query(default=False),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> FileResponse:
        allowed_folders = {"Photos": "image/jpeg", "Videos": "video/mp4", "Voice": "audio/mp4", "Screen": "video/mp4"}
        if folder not in allowed_folders:
            raise HTTPException(status_code=404, detail="Invalid folder")
        safe = Path(filename).name
        if safe != filename or ".." in safe:
            raise HTTPException(status_code=400, detail="Invalid filename")
        settings = load_settings()
        base = Path(str(settings.get("save_dir") or (Path.home() / "Downloads" / "Argo")))
        target = base / folder / safe
        if not target.exists() or not target.is_file():
            raise HTTPException(status_code=404, detail="File not found")
        mime = allowed_folders[folder]
        low = safe.lower()
        if low.endswith(".png"):
            mime = "image/png"
        elif low.endswith(".mp3"):
            mime = "audio/mpeg"
        elif low.endswith(".wav"):
            mime = "audio/wav"
        elif low.endswith(".webm"):
            mime = "video/webm"
        headers = {"Content-Disposition": f'attachment; filename="{safe}"'} if download else {}
        return FileResponse(target, media_type=mime, headers=headers)

    @app.get("/api/devices/{device_id}/captures")
    def list_device_captures(device_id: str, limit: int = Query(default=60, ge=1, le=200), user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        items = db.list_captures(user["id"], device_id, limit=limit)
        seen_names: set[str] = set()
        for it in items:
            it["url"] = f"/api/transfers/{it['transfer_id']}"
            seen_names.add(str(it.get("filename") or ""))

        # Also include every real file in Downloads\Argo\{Photos,Videos,Voice,Screen} so older recordings always show up!
        settings = load_settings()
        base = Path(str(settings.get("save_dir") or (Path.home() / "Downloads" / "Argo")))
        folder_meta = [
            ("Screen", "screen_record", "video/mp4"),
            ("Voice", "audio_capture", "audio/mp4"),
            ("Videos", "video_capture", "video/mp4"),
            ("Photos", "photo_capture", "image/jpeg"),
        ]
        disk_items: list[dict[str, Any]] = []
        for folder, kind, mime in folder_meta:
            d = base / folder
            if not d.exists():
                continue
            for fp in d.iterdir():
                if not fp.is_file() or fp.name in seen_names or fp.stat().st_size < 100:
                    continue
                disk_items.append({
                    "transfer_id": f"local_{folder}_{fp.name}",
                    "kind": kind,
                    "filename": fp.name,
                    "mime": mime,
                    "size": fp.stat().st_size,
                    "saved_path": str(fp),
                    "transcript": "",
                    "created_at": int(fp.stat().st_mtime),
                    "url": f"/api/saved-media/{folder}/{urllib.parse.quote(fp.name)}" if "urllib" in dir() else f"/api/saved-media/{folder}/{fp.name}",
                })
        merged = items + disk_items
        merged.sort(key=lambda x: int(x.get("created_at") or 0), reverse=True)
        return {"captures": merged[:limit]}

    @app.delete("/api/captures/{transfer_id}")
    def delete_capture_api(
        transfer_id: str,
        filename: str = Query(default=""),
        folder: str = Query(default=""),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        removed_paths: list[str] = []
        rec = db.delete_capture(user["id"], transfer_id)
        if rec and rec.get("saved_path"):
            p = Path(str(rec["saved_path"]))
            if p.exists() and p.is_file():
                try:
                    p.unlink()
                    removed_paths.append(str(p))
                except OSError:
                    pass
        if rec and not filename:
            filename = str(rec.get("filename") or "")

        # Remove from transfers cache directory
        if re.fullmatch(r"[a-f0-9]{16,32}", transfer_id):
            transfer_registry.pop(transfer_id, None)
            for match in transfers_dir.glob(f"{transfer_id}_*"):
                try:
                    match.unlink()
                    removed_paths.append(str(match))
                except OSError:
                    pass

        # Also remove from custom save_dir/{Screen,Voice,Videos,Photos}
        settings = load_settings()
        base = Path(str(settings.get("save_dir") or (Path.home() / "Downloads" / "Argo")))
        safe_name = Path(filename).name if filename else ""
        if safe_name and ".." not in safe_name:
            search_folders = [folder] if folder in ("Screen", "Voice", "Videos", "Photos") else ["Screen", "Voice", "Videos", "Photos"]
            for fld in search_folders:
                target = base / fld / safe_name
                if target.exists() and target.is_file():
                    try:
                        target.unlink()
                        removed_paths.append(str(target))
                    except OSError:
                        pass
            if (base / safe_name).exists():
                try:
                    (base / safe_name).unlink()
                    removed_paths.append(str(base / safe_name))
                except OSError:
                    pass
        return {"ok": True, "removed": len(removed_paths)}

    @app.post("/api/transfers/{transfer_id}/transcribe")
    async def transcribe_transfer(
        transfer_id: str,
        payload: dict[str, Any] | None = None,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        manual_text = str((payload or {}).get("transcript") or "").strip()
        if manual_text:
            db.update_capture_transcript(user["id"], transfer_id, manual_text)
            return {"ok": True, "transcript": manual_text, "engine": "manual"}
        meta = transfer_registry.get(transfer_id)
        path = Path(meta["path"]) if meta else None
        if path is None or not path.exists():
            matches = list(transfers_dir.glob(f"{transfer_id}_*"))
            if matches:
                path = matches[0]
        if path is None or not path.exists():
            return {"ok": False, "detail": "Audio file not found on disk"}

        def _run_whisper() -> tuple[bool, str, str]:
            try:
                from faster_whisper import WhisperModel  # type: ignore
                model = WhisperModel("tiny", compute_type="int8")
                segs, _ = model.transcribe(str(path))
                return True, " ".join(s.text.strip() for s in segs).strip(), "faster-whisper"
            except Exception:
                pass
            try:
                import whisper  # type: ignore
                model = whisper.load_model("tiny")
                res = model.transcribe(str(path))
                return True, str(res.get("text") or "").strip(), "whisper"
            except Exception:
                return False, "", "none"

        ok, txt, eng = await asyncio.to_thread(_run_whisper)
        if ok:
            db.update_capture_transcript(user["id"], transfer_id, txt)
            return {"ok": True, "transcript": txt, "engine": eng}
        return {"ok": False, "detail": "Install faster-whisper (pip install faster-whisper) for automatic AI transcription, or type a note below."}

    @app.get("/api/geofences")
    def list_geofences_api(device_id: str | None = Query(default=None), user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        return {"geofences": db.list_geofences(user["id"], device_id)}

    @app.post("/api/geofences")
    def create_geofence_api(payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        gf = db.create_geofence(
            user["id"],
            str(payload.get("device_id") or ""),
            str(payload.get("name") or "Zone"),
            float(payload.get("lat") or 0.0),
            float(payload.get("lon") or 0.0),
            float(payload.get("radius_m") or 250.0),
            bool(payload.get("auto_silent", False)),
        )
        return {"ok": True, "geofence": gf}

    @app.put("/api/geofences/{gid}")
    def update_geofence_api(gid: str, payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        gf = db.update_geofence(user["id"], gid, payload)
        if not gf:
            raise HTTPException(status_code=404, detail="Geofence not found")
        return {"ok": True, "geofence": gf}

    @app.delete("/api/geofences/{gid}")
    def delete_geofence_api(gid: str, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        db.delete_geofence(user["id"], gid)
        return {"ok": True}

    @app.get("/api/automations")
    def list_automations_api(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        return {"automations": db.list_automations(user["id"])}

    @app.post("/api/automations")
    def create_automation_api(payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        rule = db.create_automation(
            user["id"],
            str(payload.get("name") or "Rule"),
            str(payload.get("trigger_type") or "battery_below"),
            str(payload.get("trigger_value") or "15"),
            str(payload.get("action_type") or "alert"),
            str(payload.get("action_value") or ""),
        )
        return {"ok": True, "automation": rule}

    @app.put("/api/automations/{aid}")
    def update_automation_api(aid: str, payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        rule = db.update_automation(user["id"], aid, payload)
        if not rule:
            raise HTTPException(status_code=404, detail="Automation not found")
        return {"ok": True, "automation": rule}

    @app.delete("/api/automations/{aid}")
    def delete_automation_api(aid: str, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        db.delete_automation(user["id"], aid)
        return {"ok": True}

    @app.post("/api/devices/{device_id}/lost-mode")
    async def trigger_lost_mode(device_id: str, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        await hub.send_command(user["id"], device_id, "lost_mode", {}, await_ack=False)
        return {"ok": True, "detail": "Lost Mode activated: locked, 1s GPS, max siren, selfie triggered"}

    @app.post("/api/devices/{device_id}/export-data")
    def export_device_data(device_id: str, payload: dict[str, Any], user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        kind = str(payload.get("kind") or "sms")
        items = payload.get("items") or []
        settings = load_settings()
        base = Path(str(settings.get("save_dir") or (Path.home() / "Downloads" / "Argo")))
        out_dir = base / "Backups"
        out_dir.mkdir(parents=True, exist_ok=True)
        stamp = time.strftime("%Y%m%d_%H%M%S")
        if kind == "contacts":
            out_file = out_dir / f"contacts_{stamp}.vcf"
            lines = []
            for c in items:
                name = str(c.get("name") or "").strip()
                num = str(c.get("number") or "").strip()
                if num:
                    lines.append(f"BEGIN:VCARD\nVERSION:3.0\nFN:{name or num}\nTEL:{num}\nEND:VCARD")
            out_file.write_text("\n".join(lines), encoding="utf-8")
        else:
            out_file = out_dir / f"sms_{stamp}.json"
            out_file.write_text(json.dumps(items, indent=2, ensure_ascii=False), encoding="utf-8")
        return {"ok": True, "saved_path": str(out_file), "count": len(items)}

    @app.post("/api/devices/broadcast-file")
    async def broadcast_file_to_devices(
        file: UploadFile = File(...),
        device_ids: str = Form(default=""),
        target_dir: str = Form(default="/storage/emulated/0/Download"),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        safe_name = re.sub(r"[^A-Za-z0-9._\- ]+", "_", Path(file.filename or "shared.bin").name).strip() or "shared.bin"
        transfer_id = secrets.token_hex(12)
        dest = outbox_dir / f"{transfer_id}_{safe_name}"
        with open(dest, "wb") as fh:
            shutil.copyfileobj(file.file, fh)
        ids = [x.strip() for x in device_ids.split(",") if x.strip()]
        targets = [d for d in db.list_devices(user["id"]) if not ids or d["id"] in ids]
        sent = 0
        for d in targets:
            outbox_registry[transfer_id] = {
                "transfer_id": transfer_id,
                "owner_id": user["id"],
                "device_id": d["id"],
                "filename": safe_name,
                "path": str(dest),
                "target_dir": target_dir,
            }
            res = await hub.send_command(
                user["id"],
                d["id"],
                "download_file",
                {"transfer_id": transfer_id, "target_dir": target_dir, "filename": safe_name},
                await_ack=False,
            )
            if res.get("ok"):
                sent += 1
        return {"ok": True, "sent": sent, "total": len(targets), "filename": safe_name}

    @app.post("/api/settings/browse-folder")
    async def browse_save_folder(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        def _pick() -> str:
            ps_script = (
                "Add-Type -AssemblyName System.Windows.Forms; "
                "$f = New-Object System.Windows.Forms.FolderBrowserDialog; "
                "$f.Description = 'Choose Argo Save Folder (Photos, Videos, Voice, Screen)'; "
                "$f.ShowNewFolderButton = $true; "
                "if ($f.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { Write-Output $f.SelectedPath }"
            )
            proc = subprocess.run(
                ["powershell", "-NoProfile", "-STA", "-Command", ps_script],
                capture_output=True,
                text=True,
                timeout=120,
            )
            return proc.stdout.strip()

        chosen = await asyncio.to_thread(_pick)
        if chosen:
            save_settings({"save_dir": chosen})
        return {"ok": bool(chosen), "save_dir": chosen}

    @app.post("/api/devices/{device_id}/clear-memory")
    async def clear_device_memory(device_id: str, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if rc == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break
        adb_msg = ""
        if adb_exe and adb_serial:
            await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "am", "kill-all"])
            adb_msg = "ADB am kill-all executed"
        res = await hub.send_command(user["id"], device_id, "clear_memory", {}, await_ack=False)
        return {"ok": bool(res.get("ok") or adb_msg), "detail": adb_msg or "Sent clear_memory to device"}

    @app.post("/api/devices/{device_id}/screen-record/start")
    async def start_screen_record(
        device_id: str,
        payload: dict[str, Any],
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        duration_sec = int(payload.get("duration_sec") or 0)
        adb_exe = _find_adb()
        adb_serial: str | None = None
        if adb_exe:
            rc, out = await asyncio.to_thread(_run_adb, adb_exe, ["devices"])
            if rc == 0:
                for line in out.splitlines()[1:]:
                    parts = line.split()
                    if len(parts) >= 2 and parts[1] == "device":
                        adb_serial = parts[0]
                        break
        if not adb_exe or not adb_serial:
            return {"ok": False, "detail": "Connect phone via ADB (USB or Wireless Debugging) for screen recording."}

        # Stop any prior active recording on this device
        old = _active_screen_recs.pop(device_id, None)
        if old and old.get("proc") and old["proc"].poll() is None:
            await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "pkill", "-SIGINT", "screenrecord"])

        stamp = time.strftime("%Y%m%d_%H%M%S")
        remote_path = f"/sdcard/argo_screen_{stamp}.mp4"
        local_name = f"screen_{stamp}.mp4"
        limit = 180 if duration_sec <= 0 else max(3, min(180, duration_sec))
        cmd = [adb_exe, "-s", adb_serial, "shell", "screenrecord", "--time-limit", str(limit), "--bit-rate", "4000000", remote_path]
        proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        _active_screen_recs[device_id] = {
            "proc": proc,
            "adb_exe": adb_exe,
            "adb_serial": adb_serial,
            "remote_path": remote_path,
            "local_name": local_name,
            "owner_id": user["id"],
            "limit": limit,
        }
        return {"ok": True, "remote_path": remote_path, "duration_sec": limit, "detail": f"Screen recording started ({'max 3 min until Stop' if duration_sec <= 0 else f'{limit}s'})"}

    @app.post("/api/devices/{device_id}/screen-record/stop")
    async def stop_screen_record(device_id: str, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        rec = _active_screen_recs.pop(device_id, None)
        if not rec:
            return {"ok": False, "detail": "No active screen recording"}
        adb_exe = rec["adb_exe"]
        adb_serial = rec["adb_serial"]
        remote_path = rec["remote_path"]
        local_name = rec["local_name"]
        proc = rec["proc"]

        await asyncio.to_thread(_run_adb, adb_exe, ["-s", adb_serial, "shell", "pkill", "-SIGINT", "screenrecord"])
        def _wait_and_pull() -> tuple[bool, Path]:
            try:
                proc.wait(timeout=6)
            except subprocess.TimeoutExpired:
                proc.terminate()
            time.sleep(1.0)
            transfer_id = secrets.token_hex(12)
            dest = transfers_dir / f"{transfer_id}_{local_name}"
            rc, _ = _run_adb(adb_exe, ["-s", adb_serial, "pull", remote_path, str(dest)])
            _run_adb(adb_exe, ["-s", adb_serial, "shell", "rm", "-f", remote_path])
            return (rc == 0 and dest.exists() and dest.stat().st_size > 0), dest

        ok, dest = await asyncio.to_thread(_wait_and_pull)
        if not ok:
            return {"ok": False, "detail": "Could not pull screen recording MP4 from device"}
        transfer_id = dest.name.split("_", 1)[0]
        size = dest.stat().st_size
        saved_path = _auto_save_capture("screen_record", dest, local_name)
        meta = {
            "transfer_id": transfer_id,
            "owner_id": user["id"],
            "device_id": device_id,
            "filename": local_name,
            "mime": "video/mp4",
            "kind": "screen_record",
            "size": size,
            "path": str(dest),
            "saved_path": saved_path,
            "created_at": int(time.time()),
        }
        transfer_registry[transfer_id] = meta
        try:
            db.add_capture(user["id"], device_id, transfer_id, "screen_record", local_name, "video/mp4", size, saved_path)
        except Exception:
            pass
        await hub.broadcast_to_owner(
            user["id"],
            {
                "type": "file_ready",
                "device_id": device_id,
                "transfer_id": transfer_id,
                "filename": local_name,
                "mime": "video/mp4",
                "kind": "screen_record",
                "size": size,
                "saved_path": saved_path,
                "url": f"/api/transfers/{transfer_id}",
            },
        )
        return {"ok": True, "transfer_id": transfer_id, "filename": local_name, "saved_path": saved_path, "size": size, "url": f"/api/transfers/{transfer_id}"}

    @app.get("/api/settings")
    def get_settings(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        settings = load_settings()
        port = settings.get("port", 8765)
        return {
            "public_url": settings.get("public_url", ""),
            "effective_url": _effective_server_url(),
            "cloudflare_tunnel_token": settings.get("cloudflare_tunnel_token", ""),
            "auto_tunnel": settings.get("auto_tunnel", True),
            "tsnet_enabled": bool(settings.get("tsnet_enabled", False)),
            "tsnet_hostname": settings.get("tsnet_hostname", "argo-pc"),
            "tsnet_auth_key_set": bool(settings.get("tsnet_auth_key", "")),
            "tsnet": tsnet.status(),
            "location_interval_sec": settings.get("location_interval_sec", 10),
            "save_dir": settings.get("save_dir", str(Path.home() / "Downloads" / "Argo")),
            "save_subdir_by_type": bool(settings.get("save_subdir_by_type", True)),
            "local_urls": [f"http://{ip}:{port}" for ip in get_local_ips()],
            "tunnel": tunnel.status(),
        }

    @app.put("/api/settings")
    def update_settings(req: SettingsUpdateRequest, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        clean_url = req.public_url.strip().rstrip("/")
        clean_save = req.save_dir.strip()
        if clean_save:
            try:
                Path(clean_save).mkdir(parents=True, exist_ok=True)
            except OSError:
                pass
        saved = save_settings(
            {
                "public_url": clean_url,
                "cloudflare_tunnel_token": req.cloudflare_tunnel_token.strip(),
                "auto_tunnel": req.auto_tunnel,
                "location_interval_sec": req.location_interval_sec,
                "save_dir": clean_save or str(Path.home() / "Downloads" / "Argo"),
                "save_subdir_by_type": req.save_subdir_by_type,
            }
        )
        if req.auto_tunnel and os.environ.get("FLEET_DISABLE_TUNNEL") != "1":
            tunnel.start(req.cloudflare_tunnel_token.strip(), clean_url)
        elif not req.auto_tunnel:
            tunnel.stop()
        saved["tunnel"] = tunnel.status()
        return saved

    @app.get("/api/tunnel/status")
    def tunnel_status(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        ts_st = tsnet.status()
        if ts_st.get("running") and ts_st.get("url"):
            return {
                "available": True,
                "running": True,
                "mode": "tsnet",
                "public_url": ts_st["url"],
                "error": None,
                "tsnet": ts_st,
            }
        st = tunnel.status()
        saved_url = str(load_settings().get("public_url") or "").strip().rstrip("/")
        if not st.get("public_url") and saved_url:
            st["public_url"] = saved_url
            if re.match(r"^https?://100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.", saved_url):
                st["mode"] = "tailscale"
        st["tsnet"] = ts_st
        return st

    @app.get("/api/tsnet/status")
    def get_tsnet_status(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        settings = load_settings()
        st = tsnet.status()
        st["enabled"] = bool(settings.get("tsnet_enabled", False))
        st["hostname"] = settings.get("tsnet_hostname", "argo-pc")
        return st

    @app.post("/api/tsnet/start")
    def start_tsnet(req: TsnetStartRequest, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        cur = load_settings()
        clean_host = re.sub(r"[^a-zA-Z0-9-]", "-", req.hostname.strip().lower()).strip("-") or "argo-pc"
        key = req.auth_key.strip() or str(cur.get("tsnet_auth_key") or "")
        save_settings({
            "tsnet_enabled": True,
            "tsnet_hostname": clean_host,
            "tsnet_auth_key": key,
            "auto_tunnel": False,
        })
        tunnel.stop()
        return tsnet.start(auth_key=key, hostname=clean_host)

    @app.post("/api/tsnet/stop")
    def stop_tsnet(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        save_settings({"tsnet_enabled": False})
        tsnet.stop()
        return tsnet.status()

    @app.post("/api/tunnel/restart")
    def tunnel_restart(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        return tunnel.start()

    @app.post("/api/pairing/create")
    def create_pairing(req: CreatePairingRequest, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        pairing = db.create_pairing_code(user["id"], req.device_label)
        settings = load_settings()
        server_url = _effective_server_url()
        qr_payload = json.dumps(
            {
                "server_url": server_url,
                "code": pairing["code"],
                "email": user["email"],
            }
        )
        return {
            "code": pairing["code"],
            "expires_at": pairing["expires_at"],
            "server_url": server_url,
            "tunnel": tunnel.status(),
            "local_urls": [f"http://{ip}:{settings.get('port', 8765)}" for ip in get_local_ips()],
            "qr_payload": qr_payload,
            "qr_base64": _generate_qr_base64(qr_payload),
        }

    @app.post("/api/admin/pair/create")
    def create_admin_pair(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        code_row = db.create_admin_link_code(user["id"])
        settings = load_settings()
        server_url = _effective_server_url()
        local_urls = [f"http://{ip}:{settings.get('port', 8765)}" for ip in get_local_ips()]
        qr_payload = json.dumps(
            {
                "type": "argo_admin",
                "server_url": server_url,
                "admin_code": code_row["code"],
                "email": user["email"],
                "discovery_secret": user.get("discovery_secret", ""),
                "local_urls": local_urls,
            }
        )
        return {
            "code": code_row["code"],
            "expires_at": code_row["expires_at"],
            "server_url": server_url,
            "local_urls": local_urls,
            "discovery_secret": user.get("discovery_secret", ""),
            "qr_payload": qr_payload,
            "qr_base64": _generate_qr_base64(qr_payload),
        }

    @app.post("/api/admin/pair/redeem")
    def redeem_admin_pair(req: RedeemAdminLinkRequest, request: Request) -> dict[str, Any]:
        ip_key = f"redeem_admin:{_client_ip(request)}"
        glob_key = "redeem_admin:__global__"
        _check_rate_limit(ip_key, limit=5, window_sec=600)
        _check_rate_limit(glob_key, limit=15, window_sec=600)
        row = db.consume_admin_link_code(req.code)
        if not row:
            _record_rate_failure(ip_key, window_sec=600)
            _record_rate_failure(glob_key, window_sec=600)
            raise HTTPException(status_code=400, detail="Invalid or expired admin link code")
        _clear_rate_limit(ip_key)
        _clear_rate_limit(glob_key)
        user = db.get_user_by_id(row["owner_id"])
        if not user:
            raise HTTPException(status_code=400, detail="Owner account not found")
        token = create_token({"sub": user["id"], "email": user["email"], "role": "user"}, expires_in_sec=30 * 86400)
        port = load_settings().get("port", 8765)
        safe_user = {
            "id": user["id"],
            "email": user["email"],
            "name": user["name"],
            "created_at": user["created_at"],
        }
        return {
            "token": token,
            "user": safe_user,
            "discovery_secret": user.get("discovery_secret", ""),
            "public_url": _effective_server_url(),
            "local_urls": [f"http://{ip}:{port}" for ip in get_local_ips()],
        }

    @app.post("/api/pairing/redeem")
    def redeem_pairing(req: RedeemPairingRequest, request: Request) -> dict[str, Any]:
        ip_key = f"redeem_pair:{_client_ip(request)}"
        glob_key = "redeem_pair:__global__"
        _check_rate_limit(ip_key, limit=5, window_sec=600)
        _check_rate_limit(glob_key, limit=15, window_sec=600)
        pairing = db.consume_pairing_code(req.code)
        if not pairing:
            _record_rate_failure(ip_key, window_sec=600)
            _record_rate_failure(glob_key, window_sec=600)
            raise HTTPException(status_code=400, detail="Invalid or expired pairing code")
        _clear_rate_limit(ip_key)
        _clear_rate_limit(glob_key)
        owner = db.get_user_by_id(pairing["owner_id"])
        if not owner:
            raise HTTPException(status_code=400, detail="Owner account not found")
        label = pairing.get("device_label") or req.device_name
        device = db.upsert_device(
            owner_id=owner["id"],
            name=label,
            model=req.model,
            manufacturer=req.manufacturer,
            android_version=req.android_version,
            device_id=req.device_id,
        )
        device_token = create_token(
            {
                "sub": device["id"],
                "owner_id": owner["id"],
                "tv": device["token_version"],
                "role": "device",
            },
            expires_in_sec=None,
        )
        if tunnel.public_url and os.environ.get("FLEET_DISABLE_TUNNEL") != "1":
            local_urls = [f"http://{ip}:{port_num}" for ip in get_local_ips()]
            publish_endpoint(owner.get("discovery_secret", ""), tunnel.public_url, local_urls)
        return {
            "device_id": device["id"],
            "device_name": device["name"],
            "device_token": device_token,
            "owner_email": owner["email"],
            "discovery_secret": owner.get("discovery_secret", ""),
            "local_urls": [f"http://{ip}:{load_settings().get('port', 8765)}" for ip in get_local_ips()],
        }

    @app.post("/api/device/login-pair")
    def device_login_pair(req: DirectLoginPairRequest, request: Request) -> dict[str, Any]:
        rk = f"login:{_client_ip(request)}"
        _check_rate_limit(rk, limit=8, window_sec=300)
        user = db.get_user_by_email(req.email)
        if not user or not verify_password(req.password, user["password_hash"]):
            _record_rate_failure(rk, window_sec=300)
            raise HTTPException(status_code=401, detail="Invalid email or password")
        _clear_rate_limit(rk)
        device = db.upsert_device(
            owner_id=user["id"],
            name=req.device_name,
            model=req.model,
            manufacturer=req.manufacturer,
            android_version=req.android_version,
            device_id=req.device_id,
        )
        device_token = create_token(
            {
                "sub": device["id"],
                "owner_id": user["id"],
                "tv": device["token_version"],
                "role": "device",
            },
            expires_in_sec=None,
        )
        if tunnel.public_url and os.environ.get("FLEET_DISABLE_TUNNEL") != "1":
            local_urls = [f"http://{ip}:{port_num}" for ip in get_local_ips()]
            publish_endpoint(owner.get("discovery_secret", ""), tunnel.public_url, local_urls)
        if tunnel.public_url and os.environ.get("FLEET_DISABLE_TUNNEL") != "1":
            local_urls = [f"http://{ip}:{port_num}" for ip in get_local_ips()]
            publish_endpoint(user.get("discovery_secret", ""), tunnel.public_url, local_urls)
        return {
            "device_id": device["id"],
            "device_name": device["name"],
            "device_token": device_token,
            "owner_email": user["email"],
            "discovery_secret": user.get("discovery_secret", ""),
            "local_urls": [f"http://{ip}:{load_settings().get('port', 8765)}" for ip in get_local_ips()],
        }

    @app.get("/api/devices")
    def list_devices(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        devices = db.list_devices(user["id"])
        for d in devices:
            d["online"] = hub.is_online(d["id"])
        return {"devices": devices}

    @app.patch("/api/devices/{device_id}")
    def rename_device(
        device_id: str,
        req: RenameDeviceRequest,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        if not db.rename_device(user["id"], device_id, req.name):
            raise HTTPException(status_code=404, detail="Device not found")
        return {"ok": True}

    @app.delete("/api/devices/{device_id}")
    async def delete_device(device_id: str, user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
        deleted = db.delete_device(user["id"], device_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Device not found")
        await hub.disconnect_device(device_id, reason="Unpaired by owner")
        return {"ok": True}

    @app.get("/api/devices/{device_id}/locations")
    def device_locations(
        device_id: str,
        limit: int = Query(default=100, ge=1, le=1000),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        return {"locations": db.get_location_history(device_id, limit=limit)}

    @app.get("/api/devices/{device_id}/logs")
    def device_logs(
        device_id: str,
        limit: int = Query(default=50, ge=1, le=500),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        return {"logs": db.get_audit_logs(user["id"], device_id=device_id, limit=limit)}

    @app.post("/api/devices/{device_id}/command")
    async def run_device_command(
        device_id: str,
        req: CommandRequest,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> JSONResponse:
        res = await hub.send_command(
            owner_id=user["id"],
            device_id=device_id,
            command=req.command,
            params=req.params,
            await_ack=req.await_ack,
        )
        status = 200 if res.get("ok") else 409
        return JSONResponse(res, status_code=status)

    @app.post("/api/devices/broadcast")
    async def broadcast_command(
        req: BroadcastCommandRequest,
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        return await hub.broadcast_command(
            owner_id=user["id"],
            device_ids=req.device_ids,
            command=req.command,
            params=req.params,
        )

    @app.post("/api/device/upload")
    async def device_upload(
        file: UploadFile = File(...),
        kind: str = Form(default="file"),
        token: str | None = Query(default=None),
        authorization: str | None = Header(default=None),
    ) -> dict[str, Any]:
        device = _authenticate_device(authorization, token)
        safe_name = re.sub(r"[^A-Za-z0-9._\- ]+", "_", Path(file.filename or "upload.bin").name).strip() or "upload.bin"
        transfer_id = secrets.token_hex(12)
        dest = transfers_dir / f"{transfer_id}_{safe_name}"
        with open(dest, "wb") as fh:
            shutil.copyfileobj(file.file, fh)
        size = dest.stat().st_size
        saved_path = _auto_save_capture(kind, dest, safe_name)
        meta = {
            "transfer_id": transfer_id,
            "owner_id": device["owner_id"],
            "device_id": device["id"],
            "filename": safe_name,
            "mime": file.content_type or "application/octet-stream",
            "kind": kind,
            "size": size,
            "path": str(dest),
            "saved_path": saved_path,
            "created_at": int(time.time()),
        }
        transfer_registry[transfer_id] = meta
        if kind in ("photo_capture", "video_capture", "audio_capture", "screen_record", "apk_backup"):
            try:
                db.add_capture(device["owner_id"], device["id"], transfer_id, kind, safe_name, meta["mime"], size, saved_path)
            except Exception:
                pass
        await hub.broadcast_to_owner(
            device["owner_id"],
            {
                "type": "file_ready",
                "device_id": device["id"],
                "transfer_id": transfer_id,
                "filename": safe_name,
                "mime": meta["mime"],
                "kind": kind,
                "size": size,
                "saved_path": saved_path,
                "url": f"/api/transfers/{transfer_id}",
            },
        )
        return {"ok": True, "transfer_id": transfer_id, "size": size}

    @app.get("/api/transfers/{transfer_id}")
    def get_transfer(
        transfer_id: str,
        download: bool = Query(default=False),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> FileResponse:
        meta = transfer_registry.get(transfer_id)
        if meta:
            if meta["owner_id"] != user["id"]:
                raise HTTPException(status_code=404, detail="Transfer not found")
            path = Path(meta["path"])
            filename = meta["filename"]
            mime = meta["mime"]
        else:
            # Disk fallback so previously captured files stay downloadable after PC restart
            if not re.fullmatch(r"[a-f0-9]{16,32}", transfer_id):
                raise HTTPException(status_code=404, detail="Transfer not found")
            matches = list(transfers_dir.glob(f"{transfer_id}_*"))
            if not matches:
                raise HTTPException(status_code=404, detail="Transfer not found")
            path = matches[0]
            filename = path.name.split("_", 1)[1] if "_" in path.name else path.name
            mime = "application/octet-stream"
        if not path.exists():
            raise HTTPException(status_code=404, detail="File missing")
        headers = {"Content-Disposition": f'attachment; filename="{filename}"'} if download else {}
        return FileResponse(path, media_type=mime, headers=headers)

    @app.post("/api/devices/{device_id}/upload-to-device")
    async def upload_to_device(
        device_id: str,
        file: UploadFile = File(...),
        target_dir: str = Form(default="/storage/emulated/0/Download"),
        user: dict[str, Any] = Depends(get_current_user),
    ) -> dict[str, Any]:
        device = db.get_device(device_id)
        if not device or device["owner_id"] != user["id"]:
            raise HTTPException(status_code=404, detail="Device not found")
        safe_name = re.sub(r"[^A-Za-z0-9._\- ]+", "_", Path(file.filename or "shared_file").name).strip() or "shared_file"
        transfer_id = secrets.token_hex(12)
        dest = outbox_dir / f"{transfer_id}_{safe_name}"
        with open(dest, "wb") as fh:
            shutil.copyfileobj(file.file, fh)
        outbox_registry[transfer_id] = {
            "device_id": device_id,
            "filename": safe_name,
            "path": str(dest),
            "size": dest.stat().st_size,
        }
        res = await hub.send_command(
            owner_id=user["id"],
            device_id=device_id,
            command="download_file",
            params={
                "transfer_id": transfer_id,
                "filename": safe_name,
                "target_dir": target_dir.strip() or "/storage/emulated/0/Download",
            },
        )
        return {"ok": res.get("ok", False), "transfer_id": transfer_id, "dispatch": res}

    @app.get("/api/device/download/{transfer_id}")
    def device_download_outbox(
        transfer_id: str,
        token: str | None = Query(default=None),
        authorization: str | None = Header(default=None),
    ) -> FileResponse:
        device = _authenticate_device(authorization, token)
        meta = outbox_registry.get(transfer_id)
        if not meta or meta["device_id"] != device["id"]:
            raise HTTPException(status_code=404, detail="Outbox file not found")
        path = Path(meta["path"])
        if not path.exists():
            raise HTTPException(status_code=404, detail="File missing")
        return FileResponse(path, filename=meta["filename"])

    @app.websocket("/ws/device")
    async def ws_device(websocket: WebSocket) -> None:
        token = websocket.query_params.get("token") or ""
        if not token:
            auth_hdr = websocket.headers.get("authorization") or ""
            if auth_hdr.lower().startswith("bearer "):
                token = auth_hdr.split(" ", 1)[1].strip()

        payload = verify_token(token)
        if not payload or payload.get("role") != "device":
            await websocket.close(code=4401, reason="Unauthorized device token")
            return

        device_id = str(payload.get("sub") or "")
        owner_id = str(payload.get("owner_id") or "")
        device = db.get_device(device_id)
        if not device or device["owner_id"] != owner_id or device["token_version"] != payload.get("tv"):
            await websocket.close(code=4403, reason="Device revoked or unknown")
            return

        await websocket.accept()
        await hub.register_device(device_id, owner_id, websocket)
        try:
            while True:
                raw = await websocket.receive_text()
                try:
                    data = json.loads(raw)
                except json.JSONDecodeError:
                    continue
                if isinstance(data, dict):
                    if data.get("type") == "hello":
                        await hub.register_device(device_id, owner_id, websocket, hello_info=data)
                    else:
                        await hub.handle_device_message(device_id, owner_id, data)
        except WebSocketDisconnect:
            pass
        finally:
            await hub.unregister_device(device_id, owner_id, websocket)

    @app.websocket("/ws/client")
    async def ws_client(websocket: WebSocket) -> None:
        token = websocket.query_params.get("token") or ""
        payload = verify_token(token)
        if not payload or payload.get("role") != "user":
            await websocket.close(code=4401, reason="Unauthorized user token")
            return

        owner_id = str(payload.get("sub") or "")
        user = db.get_user_by_id(owner_id)
        if not user:
            await websocket.close(code=4401, reason="Unknown user")
            return

        await websocket.accept()
        hub.register_client(owner_id, websocket)

        # Push initial snapshot of devices and cached frames
        devices = db.list_devices(owner_id)
        for d in devices:
            d["online"] = hub.is_online(d["id"])
        await websocket.send_json({"type": "snapshot", "devices": devices})

        try:
            while True:
                raw = await websocket.receive_text()
                try:
                    data = json.loads(raw)
                except json.JSONDecodeError:
                    continue
                if not isinstance(data, dict):
                    continue
                msg_type = data.get("type")
                if msg_type == "command":
                    device_id = str(data.get("device_id") or "")
                    command = str(data.get("command") or "")
                    params = data.get("params") or {}
                    res = await hub.send_command(
                        owner_id=owner_id,
                        device_id=device_id,
                        command=command,
                        params=params,
                        await_ack=False,
                    )
                    if not res.get("ok"):
                        await websocket.send_json({"type": "error", "device_id": device_id, "message": res.get("error")})
                elif msg_type == "request_cached_frame":
                    device_id = str(data.get("device_id") or "")
                    dev = db.get_device(device_id)
                    if dev and dev["owner_id"] == owner_id and device_id in hub.latest_frames:
                        await websocket.send_json(hub.latest_frames[device_id])
                elif msg_type in ("ptt_start", "ptt_audio", "ptt_stop"):
                    device_id = str(data.get("device_id") or "")
                    sent = await hub.relay_ptt_to_devices(owner_id, device_id, data)
                    if msg_type == "ptt_start" and sent == 0:
                        await websocket.send_json({"type": "error", "device_id": device_id, "message": "Target phone is offline for Walkie-Talkie"})
        except WebSocketDisconnect:
            pass
        finally:
            hub.unregister_client(owner_id, websocket)

    return app


app = create_app()

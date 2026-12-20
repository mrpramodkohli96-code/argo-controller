"""Configuration and runtime network helpers for PC Fleet Controller."""

from __future__ import annotations

import json
import os
import secrets
import socket
import sys
from pathlib import Path
from typing import Any


IS_FROZEN = bool(getattr(sys, "frozen", False))
BASE_DIR = Path(sys.executable).resolve().parent if IS_FROZEN else Path(__file__).resolve().parent.parent
RESOURCE_DIR = Path(getattr(sys, "_MEIPASS", BASE_DIR)) if IS_FROZEN else BASE_DIR


def get_data_dir() -> Path:
    custom = os.environ.get("FLEET_DATA_DIR")
    if custom:
        path = Path(custom)
    elif IS_FROZEN and os.environ.get("LOCALAPPDATA"):
        path = Path(os.environ["LOCALAPPDATA"]) / "Argo"
    else:
        path = BASE_DIR / "data"
    path.mkdir(parents=True, exist_ok=True)
    return path


def get_secret_key() -> bytes:
    env_key = os.environ.get("FLEET_SECRET_KEY")
    if env_key:
        return env_key.encode("utf-8")
    key_file = get_data_dir() / "secret.key"
    if key_file.exists():
        raw = key_file.read_text(encoding="utf-8").strip()
        if raw:
            return raw.encode("utf-8")
    generated = secrets.token_urlsafe(48)
    key_file.write_text(generated, encoding="utf-8")
    return generated.encode("utf-8")


def get_local_ips() -> list[str]:
    ips: list[str] = []
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if not ip.startswith("127.") and ip not in ips:
                ips.append(ip)
    except OSError:
        pass
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            primary = s.getsockname()[0]
            if primary and not primary.startswith("127.") and primary not in ips:
                ips.insert(0, primary)
    except OSError:
        pass
    return ips or ["127.0.0.1"]


def load_settings(port: int = 8765) -> dict[str, Any]:
    settings_path = get_data_dir() / "settings.json"
    local_ips = get_local_ips()
    default_url = f"http://{local_ips[0]}:{port}"
    default_save_dir = str(Path.home() / "Downloads" / "Argo")
    defaults: dict[str, Any] = {
        "public_url": "",
        "fallback_local_url": default_url,
        "cloudflare_tunnel_token": "",
        "auto_tunnel": True,
        "tsnet_enabled": False,
        "tsnet_hostname": "argo-pc",
        "tsnet_auth_key": "",
        "port": port,
        "location_interval_sec": 10,
        "save_dir": default_save_dir,
        "save_subdir_by_type": True,
    }
    if settings_path.exists():
        try:
            stored = json.loads(settings_path.read_text(encoding="utf-8"))
            if isinstance(stored, dict):
                defaults.update(stored)
        except (OSError, json.JSONDecodeError):
            pass
    return defaults


def save_settings(updates: dict[str, Any]) -> dict[str, Any]:
    current = load_settings()
    current.update(updates)
    settings_path = get_data_dir() / "settings.json"
    settings_path.write_text(json.dumps(current, indent=2), encoding="utf-8")
    return current

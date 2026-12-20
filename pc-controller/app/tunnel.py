"""Automatic public internet tunnel (Cloudflare Tunnel) so phones can pair and track from anywhere."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import threading
from pathlib import Path
from typing import Any

from .config import BASE_DIR, load_settings


TUNNEL_URL_RE = re.compile(r"https://[a-zA-Z0-9-]+\.trycloudflare\.com")


def find_cloudflared() -> str | None:
    bundled = BASE_DIR / "bin" / ("cloudflared.exe" if os.name == "nt" else "cloudflared")
    if bundled.exists():
        return str(bundled)
    return shutil.which("cloudflared")


class TunnelManager:
    def __init__(self, port: int = 8765, on_url_ready: Any = None) -> None:
        self.port = port
        self.on_url_ready = on_url_ready
        self._lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None
        self._reader_thread: threading.Thread | None = None
        self.public_url: str | None = None
        self.mode: str = "none"
        self.last_error: str | None = None
        self._stopping = False

    def is_running(self) -> bool:
        return self._proc is not None and self._proc.poll() is None

    def status(self) -> dict[str, Any]:
        return {
            "available": find_cloudflared() is not None,
            "running": self.is_running(),
            "mode": self.mode,
            "public_url": self.public_url,
            "error": self.last_error,
        }

    def start(self, tunnel_token: str | None = None, custom_public_url: str | None = None) -> dict[str, Any]:
        with self._lock:
            self._stop_locked()
            exe = find_cloudflared()
            if not exe:
                self.mode = "none"
                self.last_error = "cloudflared binary not found"
                return self.status()

            settings = load_settings(self.port)
            token = (tunnel_token if tunnel_token is not None else settings.get("cloudflare_tunnel_token", "")).strip()
            saved_url = (custom_public_url if custom_public_url is not None else settings.get("public_url", "")).strip()

            if token:
                args = [exe, "tunnel", "--no-autoupdate", "run", "--token", token]
                self.mode = "named"
                self.public_url = saved_url or None
                if self.public_url and self.on_url_ready:
                    threading.Thread(target=self.on_url_ready, args=(self.public_url,), daemon=True).start()
            else:
                args = [exe, "tunnel", "--no-autoupdate", "--url", f"http://127.0.0.1:{self.port}"]
                self.mode = "quick"
                self.public_url = None

            self.last_error = None
            self._stopping = False
            creationflags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            try:
                self._proc = subprocess.Popen(
                    args,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    bufsize=1,
                    creationflags=creationflags,
                )
            except Exception as exc:
                self.last_error = str(exc)
                self._proc = None
                return self.status()

            self._reader_thread = threading.Thread(target=self._watch_output, daemon=True)
            self._reader_thread.start()
            return self.status()

    def _watch_output(self) -> None:
        proc = self._proc
        if proc is None or proc.stdout is None:
            return
        for line in proc.stdout:
            if self._stopping:
                break
            match = TUNNEL_URL_RE.search(line)
            if match:
                self.public_url = match.group(0)
                self.last_error = None
                if self.on_url_ready:
                    try:
                        self.on_url_ready(self.public_url)
                    except Exception:
                        pass
            elif "ERR " in line or "failed" in line.lower():
                if not self.public_url:
                    self.last_error = line.strip()[:220]
        if not self._stopping and proc.poll() not in (None, 0):
            self.last_error = self.last_error or f"Tunnel exited with code {proc.returncode}"

    def stop(self) -> None:
        with self._lock:
            self._stop_locked()

    def _stop_locked(self) -> None:
        self._stopping = True
        if self._proc is not None:
            try:
                self._proc.terminate()
                self._proc.wait(timeout=3)
            except Exception:
                try:
                    self._proc.kill()
                except Exception:
                    pass
            self._proc = None
        self.public_url = None
        self.mode = "none"

"""Embedded app-only Tailscale (tsnet) manager for Argo PC Controller.

Runs a standalone userspace `argo-tsnet.exe` helper so Argo gets its own
private Tailscale IP (100.x.y.z) without requiring the separate Tailscale
app or routing any other Windows PC traffic.
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import threading
from pathlib import Path
from typing import Any

from .config import BASE_DIR, RESOURCE_DIR, get_data_dir, load_settings


def find_tsnet_binary() -> str | None:
    exe_name = "argo-tsnet.exe" if os.name == "nt" else "argo-tsnet"
    for base in (BASE_DIR, RESOURCE_DIR):
        cand = base / "bin" / exe_name
        if cand.exists():
            return str(cand)
    return shutil.which("argo-tsnet")


class TsnetManager:
    def __init__(self, port: int = 8765, on_ready: Any = None) -> None:
        self.port = port
        self.on_ready = on_ready
        self._lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None
        self._reader_thread: threading.Thread | None = None
        self._stopping = False
        self.state: str = "stopped"
        self.ip: str | None = None
        self.dns_name: str | None = None
        self.url: str | None = None
        self.auth_url: str | None = None
        self.last_error: str | None = None

    def is_running(self) -> bool:
        return self._proc is not None and self._proc.poll() is None

    def status(self) -> dict[str, Any]:
        return {
            "available": find_tsnet_binary() is not None,
            "running": self.is_running(),
            "state": self.state if self.is_running() else ("error" if self.last_error else "stopped"),
            "ip": self.ip,
            "dns_name": self.dns_name,
            "url": self.url,
            "auth_url": self.auth_url,
            "error": self.last_error,
        }

    def start(self, auth_key: str | None = None, hostname: str | None = None) -> dict[str, Any]:
        with self._lock:
            self._stop_locked()
            exe = find_tsnet_binary()
            if not exe:
                self.state = "stopped"
                self.last_error = "argo-tsnet binary not found in bin/"
                return self.status()

            settings = load_settings(self.port)
            key = (auth_key if auth_key is not None else str(settings.get("tsnet_auth_key") or "")).strip()
            name = (hostname if hostname is not None else str(settings.get("tsnet_hostname") or "argo-pc")).strip() or "argo-pc"
            state_dir = get_data_dir() / "tsnet"
            state_dir.mkdir(parents=True, exist_ok=True)

            args = [
                exe,
                "-state-dir", str(state_dir),
                "-hostname", name,
                "-listen-port", str(self.port),
                "-target", f"http://127.0.0.1:{self.port}",
            ]
            if key:
                args += ["-auth-key", key]

            self.state = "starting"
            self.ip = None
            self.dns_name = None
            self.url = None
            self.auth_url = None
            self.last_error = None
            self._stopping = False

            creationflags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            try:
                self._proc = subprocess.Popen(
                    args,
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    bufsize=1,
                    creationflags=creationflags,
                )
            except Exception as exc:
                self.last_error = str(exc)
                self.state = "error"
                self._proc = None
                return self.status()

            self._reader_thread = threading.Thread(target=self._watch_events, daemon=True)
            self._reader_thread.start()
            return self.status()

    def _watch_events(self) -> None:
        proc = self._proc
        if proc is None or proc.stdout is None:
            return
        for raw in proc.stdout:
            if self._stopping:
                break
            line = raw.strip()
            if not line.startswith("{"):
                continue
            try:
                ev = json.loads(line)
            except Exception:
                continue
            kind = ev.get("event")
            if kind == "starting":
                self.state = "starting"
            elif kind == "auth_url":
                self.state = "auth"
                self.auth_url = str(ev.get("url") or "")
            elif kind == "running":
                self.state = "running"
                self.ip = str(ev.get("ip") or "")
                self.dns_name = str(ev.get("dns_name") or "") or None
                self.url = str(ev.get("url") or (f"http://{self.ip}:{self.port}" if self.ip else "")) or None
                self.auth_url = None
                self.last_error = None
                if self.url and self.on_ready:
                    try:
                        self.on_ready(self.url)
                    except Exception:
                        pass
            elif kind == "error":
                self.state = "error"
                self.last_error = str(ev.get("message") or "tsnet error")[:240]
        if not self._stopping and proc.poll() not in (None, 0):
            self.state = "error"
            self.last_error = self.last_error or f"argo-tsnet exited with code {proc.returncode}"

    def stop(self) -> None:
        with self._lock:
            self._stop_locked()

    def _stop_locked(self) -> None:
        self._stopping = True
        if self._proc is not None:
            try:
                if self._proc.stdin:
                    self._proc.stdin.write("quit\n")
                    self._proc.stdin.flush()
            except Exception:
                pass
            try:
                self._proc.wait(timeout=3)
            except Exception:
                try:
                    self._proc.terminate()
                    self._proc.wait(timeout=2)
                except Exception:
                    try:
                        self._proc.kill()
                    except Exception:
                        pass
            self._proc = None
        self.state = "stopped"
        self.ip = None
        self.dns_name = None
        self.url = None
        self.auth_url = None

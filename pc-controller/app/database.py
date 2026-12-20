"""SQLite persistence layer for users, paired devices, pairing codes, locations, and audit logs."""

from __future__ import annotations

import json
import secrets
import sqlite3
import threading
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator

from .config import get_data_dir


class Database:
    def __init__(self, db_path: Path | None = None) -> None:
        self.db_path = db_path or (get_data_dir() / "fleet.db")
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.Lock()
        self._init_schema()

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute("PRAGMA foreign_keys=ON")
            with conn:
                yield conn
        finally:
            conn.close()

    def _init_schema(self) -> None:
        with self._lock, self._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    email TEXT UNIQUE NOT NULL,
                    name TEXT NOT NULL,
                    password_hash TEXT NOT NULL,
                    discovery_secret TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS devices (
                    id TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    model TEXT NOT NULL DEFAULT '',
                    manufacturer TEXT NOT NULL DEFAULT '',
                    android_version TEXT NOT NULL DEFAULT '',
                    token_version INTEGER NOT NULL DEFAULT 1,
                    last_seen INTEGER NOT NULL DEFAULT 0,
                    last_telemetry TEXT NOT NULL DEFAULT '{}',
                    capabilities TEXT NOT NULL DEFAULT '{}',
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS pairing_codes (
                    code TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    device_label TEXT NOT NULL DEFAULT '',
                    expires_at INTEGER NOT NULL,
                    used INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS location_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    device_id TEXT NOT NULL,
                    lat REAL NOT NULL,
                    lon REAL NOT NULL,
                    accuracy REAL DEFAULT 0,
                    speed REAL DEFAULT 0,
                    bearing REAL DEFAULT 0,
                    altitude REAL DEFAULT 0,
                    provider TEXT DEFAULT '',
                    recorded_at INTEGER NOT NULL,
                    FOREIGN KEY (device_id) REFERENCES devices(id) ON DELETE CASCADE
                );

                CREATE INDEX IF NOT EXISTS idx_loc_device_time
                    ON location_history(device_id, recorded_at DESC);

                CREATE TABLE IF NOT EXISTS audit_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    owner_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    action TEXT NOT NULL,
                    payload TEXT NOT NULL DEFAULT '{}',
                    status TEXT NOT NULL DEFAULT 'sent',
                    created_at INTEGER NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_audit_device_time
                    ON audit_logs(device_id, created_at DESC);

                CREATE TABLE IF NOT EXISTS telemetry_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    device_id TEXT NOT NULL,
                    battery INTEGER DEFAULT -1,
                    temp_c REAL DEFAULT 0,
                    voltage_mv INTEGER DEFAULT 0,
                    charging INTEGER DEFAULT 0,
                    ram_free_gb REAL DEFAULT 0,
                    recorded_at INTEGER NOT NULL,
                    FOREIGN KEY (device_id) REFERENCES devices(id) ON DELETE CASCADE
                );

                CREATE INDEX IF NOT EXISTS idx_tel_device_time
                    ON telemetry_history(device_id, recorded_at DESC);

                CREATE TABLE IF NOT EXISTS geofences (
                    id TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    lat REAL NOT NULL,
                    lon REAL NOT NULL,
                    radius_m REAL NOT NULL DEFAULT 250,
                    enabled INTEGER NOT NULL DEFAULT 1,
                    auto_silent INTEGER NOT NULL DEFAULT 0,
                    last_state TEXT NOT NULL DEFAULT 'unknown',
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS automations (
                    id TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    trigger_type TEXT NOT NULL,
                    trigger_value TEXT NOT NULL DEFAULT '',
                    action_type TEXT NOT NULL,
                    action_value TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    last_triggered INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS captures (
                    id TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    transfer_id TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    filename TEXT NOT NULL,
                    mime TEXT NOT NULL,
                    size INTEGER NOT NULL DEFAULT 0,
                    saved_path TEXT NOT NULL DEFAULT '',
                    transcript TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
                );

                CREATE INDEX IF NOT EXISTS idx_captures_device_time
                    ON captures(device_id, created_at DESC);

                CREATE TABLE IF NOT EXISTS admin_link_codes (
                    code TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    expires_at INTEGER NOT NULL,
                    used INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
                );
                """
            )
            cols = {r["name"] for r in conn.execute("PRAGMA table_info(users)").fetchall()}
            if "discovery_secret" not in cols:
                conn.execute("ALTER TABLE users ADD COLUMN discovery_secret TEXT NOT NULL DEFAULT ''")
            dev_cols = {r["name"] for r in conn.execute("PRAGMA table_info(devices)").fetchall()}
            if "saved_passcode" not in dev_cols:
                conn.execute("ALTER TABLE devices ADD COLUMN saved_passcode TEXT NOT NULL DEFAULT ''")

    def count_users(self) -> int:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT COUNT(*) AS cnt FROM users").fetchone()
            return int(row["cnt"]) if row else 0

    def create_user(self, email: str, name: str, password_hash: str) -> dict[str, Any]:
        user_id = str(uuid.uuid4())
        now = int(time.time())
        norm_email = email.strip().lower()
        disc_secret = secrets.token_hex(32)
        with self._lock, self._connect() as conn:
            conn.execute(
                "INSERT INTO users (id, email, name, password_hash, discovery_secret, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                (user_id, norm_email, name.strip(), password_hash, disc_secret, now),
            )
        return {
            "id": user_id,
            "email": norm_email,
            "name": name.strip(),
            "discovery_secret": disc_secret,
            "created_at": now,
        }

    def get_user_by_email(self, email: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM users WHERE email = ?",
                (email.strip().lower(),),
            ).fetchone()
            if not row:
                return None
            d = dict(row)
            if not d.get("discovery_secret"):
                sec = secrets.token_hex(32)
                conn.execute("UPDATE users SET discovery_secret = ? WHERE id = ?", (sec, d["id"]))
                d["discovery_secret"] = sec
            return d

    def get_user_by_id(self, user_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT id, email, name, discovery_secret, created_at FROM users WHERE id = ?",
                (user_id,),
            ).fetchone()
            if not row:
                return None
            d = dict(row)
            if not d.get("discovery_secret"):
                sec = secrets.token_hex(32)
                conn.execute("UPDATE users SET discovery_secret = ? WHERE id = ?", (sec, d["id"]))
                d["discovery_secret"] = sec
            return d

    def get_first_user(self) -> dict[str, Any] | None:
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT id, email, name, discovery_secret, created_at FROM users ORDER BY created_at ASC LIMIT 1"
            ).fetchone()
            if not row:
                return None
            d = dict(row)
            if not d.get("discovery_secret"):
                sec = secrets.token_hex(32)
                conn.execute("UPDATE users SET discovery_secret = ? WHERE id = ?", (sec, d["id"]))
                d["discovery_secret"] = sec
            return d

    def list_discovery_secrets(self) -> list[str]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT id, discovery_secret FROM users").fetchall()
            out: list[str] = []
            for r in rows:
                sec = r["discovery_secret"]
                if not sec:
                    sec = secrets.token_hex(32)
                    conn.execute("UPDATE users SET discovery_secret = ? WHERE id = ?", (sec, r["id"]))
                out.append(sec)
            return out

    def create_pairing_code(self, owner_id: str, device_label: str = "", ttl_sec: int = 600) -> dict[str, Any]:
        expires_at = int(time.time()) + ttl_sec
        with self._lock, self._connect() as conn:
            conn.execute("DELETE FROM pairing_codes WHERE expires_at < ? OR used = 1", (int(time.time()),))
            for _ in range(10):
                code = f"{secrets.randbelow(900000) + 100000}"
                existing = conn.execute("SELECT 1 FROM pairing_codes WHERE code = ?", (code,)).fetchone()
                if not existing:
                    conn.execute(
                        "INSERT INTO pairing_codes (code, owner_id, device_label, expires_at, used) VALUES (?, ?, ?, ?, 0)",
                        (code, owner_id, device_label.strip(), expires_at),
                    )
                    return {"code": code, "expires_at": expires_at, "device_label": device_label.strip()}
        raise RuntimeError("Unable to generate unique pairing code")

    def consume_pairing_code(self, code: str) -> dict[str, Any] | None:
        now = int(time.time())
        clean = code.strip()
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM pairing_codes WHERE code = ? AND used = 0 AND expires_at >= ?",
                (clean, now),
            ).fetchone()
            if not row:
                return None
            conn.execute("UPDATE pairing_codes SET used = 1 WHERE code = ?", (clean,))
            return dict(row)

    def create_admin_link_code(self, owner_id: str, ttl_sec: int = 600) -> dict[str, Any]:
        expires_at = int(time.time()) + ttl_sec
        with self._lock, self._connect() as conn:
            conn.execute("DELETE FROM admin_link_codes WHERE expires_at < ? OR used = 1", (int(time.time()),))
            for _ in range(10):
                code = f"{secrets.randbelow(900000) + 100000}"
                existing = conn.execute("SELECT 1 FROM admin_link_codes WHERE code = ?", (code,)).fetchone()
                if not existing:
                    conn.execute(
                        "INSERT INTO admin_link_codes (code, owner_id, expires_at, used) VALUES (?, ?, ?, 0)",
                        (code, owner_id, expires_at),
                    )
                    return {"code": code, "expires_at": expires_at}
        raise RuntimeError("Unable to generate unique admin link code")

    def consume_admin_link_code(self, code: str) -> dict[str, Any] | None:
        now = int(time.time())
        clean = code.strip()
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM admin_link_codes WHERE code = ? AND used = 0 AND expires_at >= ?",
                (clean, now),
            ).fetchone()
            if not row:
                return None
            conn.execute("UPDATE admin_link_codes SET used = 1 WHERE code = ?", (clean,))
            return dict(row)

    def update_user_credentials(self, user_id: str, email: str, name: str, password_hash: str) -> dict[str, Any] | None:
        norm_email = email.strip().lower()
        with self._lock, self._connect() as conn:
            conflict = conn.execute(
                "SELECT id FROM users WHERE email = ? AND id != ?",
                (norm_email, user_id),
            ).fetchone()
            if conflict:
                return None
            conn.execute(
                "UPDATE users SET email = ?, name = ?, password_hash = ? WHERE id = ?",
                (norm_email, name.strip(), password_hash, user_id),
            )
        return self.get_user_by_id(user_id)

    def upsert_device(
        self,
        owner_id: str,
        name: str,
        model: str = "",
        manufacturer: str = "",
        android_version: str = "",
        device_id: str | None = None,
    ) -> dict[str, Any]:
        now = int(time.time())
        with self._lock, self._connect() as conn:
            if device_id:
                existing = conn.execute(
                    "SELECT * FROM devices WHERE id = ? AND owner_id = ?",
                    (device_id, owner_id),
                ).fetchone()
                if existing:
                    conn.execute(
                        """
                        UPDATE devices
                        SET name = ?, model = ?, manufacturer = ?, android_version = ?, last_seen = ?
                        WHERE id = ?
                        """,
                        (name.strip(), model, manufacturer, android_version, now, device_id),
                    )
                    row = conn.execute("SELECT * FROM devices WHERE id = ?", (device_id,)).fetchone()
                    return self._format_device(row)

            new_id = device_id or str(uuid.uuid4())
            conn.execute(
                """
                INSERT INTO devices (id, owner_id, name, model, manufacturer, android_version, token_version, last_seen, created_at)
                VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
                """,
                (new_id, owner_id, name.strip() or model or "Android Device", model, manufacturer, android_version, now, now),
            )
            row = conn.execute("SELECT * FROM devices WHERE id = ?", (new_id,)).fetchone()
            return self._format_device(row)

    def get_device(self, device_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM devices WHERE id = ?", (device_id,)).fetchone()
            return self._format_device(row) if row else None

    def list_devices(self, owner_id: str) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM devices WHERE owner_id = ? ORDER BY last_seen DESC, created_at DESC",
                (owner_id,),
            ).fetchall()
            devices = [self._format_device(r) for r in rows]
            for d in devices:
                loc = conn.execute(
                    "SELECT lat, lon, accuracy, speed, bearing, altitude, provider, recorded_at "
                    "FROM location_history WHERE device_id = ? ORDER BY recorded_at DESC, id DESC LIMIT 1",
                    (d["id"],),
                ).fetchone()
                d["last_location"] = dict(loc) if loc else None
                d["has_passcode"] = bool(d.pop("saved_passcode", ""))
            return devices

    def set_device_passcode(self, owner_id: str, device_id: str, passcode: str) -> bool:
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "UPDATE devices SET saved_passcode = ? WHERE id = ? AND owner_id = ?",
                (passcode, device_id, owner_id),
            )
            return cur.rowcount > 0

    def get_device_passcode(self, owner_id: str, device_id: str) -> str:
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT saved_passcode FROM devices WHERE id = ? AND owner_id = ?",
                (device_id, owner_id),
            ).fetchone()
            return str(row["saved_passcode"] or "") if row else ""

    def rename_device(self, owner_id: str, device_id: str, new_name: str) -> bool:
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "UPDATE devices SET name = ? WHERE id = ? AND owner_id = ?",
                (new_name.strip(), device_id, owner_id),
            )
            return cur.rowcount > 0

    def delete_device(self, owner_id: str, device_id: str) -> bool:
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "DELETE FROM devices WHERE id = ? AND owner_id = ?",
                (device_id, owner_id),
            )
            return cur.rowcount > 0

    def update_device_telemetry(
        self,
        device_id: str,
        telemetry: dict[str, Any],
        capabilities: dict[str, Any] | None = None,
    ) -> None:
        now = int(time.time())
        with self._lock, self._connect() as conn:
            if capabilities is not None:
                conn.execute(
                    "UPDATE devices SET last_seen = ?, last_telemetry = ?, capabilities = ? WHERE id = ?",
                    (now, json.dumps(telemetry), json.dumps(capabilities), device_id),
                )
            else:
                conn.execute(
                    "UPDATE devices SET last_seen = ?, last_telemetry = ? WHERE id = ?",
                    (now, json.dumps(telemetry), device_id),
                )

    def record_location(self, device_id: str, loc: dict[str, Any]) -> dict[str, Any]:
        recorded_at = int(loc.get("timestamp") or time.time())
        if recorded_at > 10_000_000_000:
            recorded_at = recorded_at // 1000
        entry = {
            "device_id": device_id,
            "lat": float(loc["lat"]),
            "lon": float(loc["lon"]),
            "accuracy": float(loc.get("accuracy") or 0),
            "speed": float(loc.get("speed") or 0),
            "bearing": float(loc.get("bearing") or 0),
            "altitude": float(loc.get("altitude") or 0),
            "provider": str(loc.get("provider") or ""),
            "recorded_at": recorded_at,
        }
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT INTO location_history (device_id, lat, lon, accuracy, speed, bearing, altitude, provider, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    entry["device_id"],
                    entry["lat"],
                    entry["lon"],
                    entry["accuracy"],
                    entry["speed"],
                    entry["bearing"],
                    entry["altitude"],
                    entry["provider"],
                    entry["recorded_at"],
                ),
            )
            conn.execute("UPDATE devices SET last_seen = ? WHERE id = ?", (int(time.time()), device_id))
        return entry

    def get_location_history(self, device_id: str, limit: int = 150) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT lat, lon, accuracy, speed, bearing, altitude, provider, recorded_at
                FROM location_history
                WHERE device_id = ?
                ORDER BY recorded_at DESC, id DESC
                LIMIT ?
                """,
                (device_id, limit),
            ).fetchall()
            return [dict(r) for r in rows]

    def add_audit_log(
        self,
        owner_id: str,
        device_id: str,
        action: str,
        payload: dict[str, Any],
        status: str = "sent",
    ) -> int:
        now = int(time.time())
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "INSERT INTO audit_logs (owner_id, device_id, action, payload, status, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                (owner_id, device_id, action, json.dumps(payload), status, now),
            )
            return int(cur.lastrowid)

    def update_audit_log_status(self, log_id: int, status: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute("UPDATE audit_logs SET status = ? WHERE id = ?", (status, log_id))

    def get_audit_logs(self, owner_id: str, device_id: str | None = None, limit: int = 60) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            if device_id:
                rows = conn.execute(
                    "SELECT * FROM audit_logs WHERE owner_id = ? AND device_id = ? ORDER BY id DESC LIMIT ?",
                    (owner_id, device_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM audit_logs WHERE owner_id = ? ORDER BY id DESC LIMIT ?",
                    (owner_id, limit),
                ).fetchall()
            result = []
            for row in rows:
                d = dict(row)
                try:
                    d["payload"] = json.loads(d["payload"])
                except Exception:
                    d["payload"] = {}
                result.append(d)
            return result

    def record_telemetry_point(self, device_id: str, telemetry: dict[str, Any]) -> None:
        now = int(time.time())
        bat = int(telemetry.get("battery") if telemetry.get("battery") is not None else -1)
        if bat < 0:
            return
        with self._lock, self._connect() as conn:
            last = conn.execute(
                "SELECT recorded_at FROM telemetry_history WHERE device_id = ? ORDER BY id DESC LIMIT 1",
                (device_id,),
            ).fetchone()
            if last and (now - int(last["recorded_at"])) < 55:
                return
            conn.execute(
                """
                INSERT INTO telemetry_history (device_id, battery, temp_c, voltage_mv, charging, ram_free_gb, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    device_id,
                    bat,
                    float(telemetry.get("battery_temp_c") or 0.0),
                    int(telemetry.get("battery_voltage_mv") or 0),
                    1 if telemetry.get("charging") else 0,
                    float(telemetry.get("ram_free_gb") or 0.0),
                    now,
                ),
            )
            cutoff = now - 7 * 86400
            conn.execute("DELETE FROM telemetry_history WHERE device_id = ? AND recorded_at < ?", (device_id, cutoff))

    def get_telemetry_history(self, device_id: str, hours: int = 24, limit: int = 240) -> list[dict[str, Any]]:
        since = int(time.time()) - max(1, hours) * 3600
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT battery, temp_c, voltage_mv, charging, ram_free_gb, recorded_at
                FROM telemetry_history
                WHERE device_id = ? AND recorded_at >= ?
                ORDER BY recorded_at ASC
                LIMIT ?
                """,
                (device_id, since, limit),
            ).fetchall()
            return [dict(r) for r in rows]

    # ---- Geofences ----
    def list_geofences(self, owner_id: str, device_id: str | None = None) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            if device_id:
                rows = conn.execute(
                    "SELECT * FROM geofences WHERE owner_id = ? AND device_id = ? ORDER BY created_at DESC",
                    (owner_id, device_id),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM geofences WHERE owner_id = ? ORDER BY created_at DESC",
                    (owner_id,),
                ).fetchall()
            return [dict(r) for r in rows]

    def create_geofence(self, owner_id: str, device_id: str, name: str, lat: float, lon: float, radius_m: float = 250.0, auto_silent: bool = False) -> dict[str, Any]:
        gid = str(uuid.uuid4())
        now = int(time.time())
        with self._lock, self._connect() as conn:
            conn.execute(
                "INSERT INTO geofences (id, owner_id, device_id, name, lat, lon, radius_m, enabled, auto_silent, last_state, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, 'unknown', ?)",
                (gid, owner_id, device_id, name.strip(), float(lat), float(lon), max(30.0, float(radius_m)), 1 if auto_silent else 0, now),
            )
            return dict(conn.execute("SELECT * FROM geofences WHERE id = ?", (gid,)).fetchone())

    def update_geofence(self, owner_id: str, gid: str, updates: dict[str, Any]) -> dict[str, Any] | None:
        allowed = {"name", "radius_m", "enabled", "auto_silent", "last_state"}
        fields = {k: v for k, v in updates.items() if k in allowed}
        if not fields:
            return None
        sets = ", ".join(f"{k} = ?" for k in fields)
        vals = list(fields.values()) + [gid, owner_id]
        with self._lock, self._connect() as conn:
            conn.execute(f"UPDATE geofences SET {sets} WHERE id = ? AND owner_id = ?", vals)
            row = conn.execute("SELECT * FROM geofences WHERE id = ? AND owner_id = ?", (gid, owner_id)).fetchone()
            return dict(row) if row else None

    def delete_geofence(self, owner_id: str, gid: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute("DELETE FROM geofences WHERE id = ? AND owner_id = ?", (gid, owner_id))

    # ---- Automations ----
    def list_automations(self, owner_id: str) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT * FROM automations WHERE owner_id = ? ORDER BY created_at DESC", (owner_id,)).fetchall()
            return [dict(r) for r in rows]

    def create_automation(self, owner_id: str, name: str, trigger_type: str, trigger_value: str, action_type: str, action_value: str = "") -> dict[str, Any]:
        aid = str(uuid.uuid4())
        now = int(time.time())
        with self._lock, self._connect() as conn:
            conn.execute(
                "INSERT INTO automations (id, owner_id, name, trigger_type, trigger_value, action_type, action_value, enabled, last_triggered, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, 1, 0, ?)",
                (aid, owner_id, name.strip(), trigger_type.strip(), str(trigger_value), action_type.strip(), str(action_value), now),
            )
            return dict(conn.execute("SELECT * FROM automations WHERE id = ?", (aid,)).fetchone())

    def update_automation(self, owner_id: str, aid: str, updates: dict[str, Any]) -> dict[str, Any] | None:
        allowed = {"name", "enabled", "trigger_value", "action_value", "last_triggered"}
        fields = {k: v for k, v in updates.items() if k in allowed}
        if not fields:
            return None
        sets = ", ".join(f"{k} = ?" for k in fields)
        vals = list(fields.values()) + [aid, owner_id]
        with self._lock, self._connect() as conn:
            conn.execute(f"UPDATE automations SET {sets} WHERE id = ? AND owner_id = ?", vals)
            row = conn.execute("SELECT * FROM automations WHERE id = ? AND owner_id = ?", (aid, owner_id)).fetchone()
            return dict(row) if row else None

    def delete_automation(self, owner_id: str, aid: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute("DELETE FROM automations WHERE id = ? AND owner_id = ?", (aid, owner_id))

    # ---- Persistent Captures ----
    def add_capture(self, owner_id: str, device_id: str, transfer_id: str, kind: str, filename: str, mime: str, size: int, saved_path: str = "", transcript: str = "") -> dict[str, Any]:
        cid = str(uuid.uuid4())
        now = int(time.time())
        with self._lock, self._connect() as conn:
            conn.execute(
                "INSERT INTO captures (id, owner_id, device_id, transfer_id, kind, filename, mime, size, saved_path, transcript, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (cid, owner_id, device_id, transfer_id, kind, filename, mime, int(size), saved_path, transcript, now),
            )
            return dict(conn.execute("SELECT * FROM captures WHERE id = ?", (cid,)).fetchone())

    def list_captures(self, owner_id: str, device_id: str | None = None, limit: int = 50) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            if device_id:
                rows = conn.execute(
                    "SELECT * FROM captures WHERE owner_id = ? AND device_id = ? ORDER BY created_at DESC LIMIT ?",
                    (owner_id, device_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM captures WHERE owner_id = ? ORDER BY created_at DESC LIMIT ?",
                    (owner_id, limit),
                ).fetchall()
            return [dict(r) for r in rows]

    def update_capture_transcript(self, owner_id: str, transfer_id: str, transcript: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute(
                "UPDATE captures SET transcript = ? WHERE owner_id = ? AND transfer_id = ?",
                (transcript, owner_id, transfer_id),
            )

    def delete_capture(self, owner_id: str, transfer_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM captures WHERE owner_id = ? AND transfer_id = ?",
                (owner_id, transfer_id),
            ).fetchone()
            conn.execute(
                "DELETE FROM captures WHERE owner_id = ? AND transfer_id = ?",
                (owner_id, transfer_id),
            )
            return dict(row) if row else None

    @staticmethod
    def _format_device(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        for key in ("last_telemetry", "capabilities"):
            try:
                d[key] = json.loads(d.get(key) or "{}")
            except Exception:
                d[key] = {}
        return d

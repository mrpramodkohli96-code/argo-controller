"""Real-time WebSocket hub connecting multiple Android devices and PC operator clients."""

from __future__ import annotations

import asyncio
import time
import uuid
from typing import Any

from fastapi import WebSocket

from .database import Database


class FleetHub:
    def __init__(self, db: Database) -> None:
        self.db = db
        self.device_sockets: dict[str, WebSocket] = {}
        self.device_owners: dict[str, str] = {}
        self.client_sockets: dict[str, set[WebSocket]] = {}
        self.latest_frames: dict[str, dict[str, Any]] = {}
        self.pending_acks: dict[str, asyncio.Future[dict[str, Any]]] = {}
        self._ack_log_ids: dict[str, int] = {}

    def is_online(self, device_id: str) -> bool:
        return device_id in self.device_sockets

    async def register_device(
        self,
        device_id: str,
        owner_id: str,
        ws: WebSocket,
        hello_info: dict[str, Any] | None = None,
    ) -> None:
        previous = self.device_sockets.get(device_id)
        if previous is not None and previous is not ws:
            try:
                await previous.close(code=4001, reason="Superseded by new connection")
            except Exception:
                pass

        self.device_sockets[device_id] = ws
        self.device_owners[device_id] = owner_id

        if hello_info:
            telemetry = hello_info.get("telemetry") or {}
            capabilities = hello_info.get("capabilities") or {}
            self.db.update_device_telemetry(device_id, telemetry, capabilities)

        await self.broadcast_to_owner(
            owner_id,
            {
                "type": "device_status",
                "device_id": device_id,
                "online": True,
                "timestamp": int(time.time()),
                "hello": hello_info or {},
            },
        )

    async def unregister_device(self, device_id: str, owner_id: str, ws: WebSocket) -> None:
        current = self.device_sockets.get(device_id)
        if current is not ws:
            return
        self.device_sockets.pop(device_id, None)
        self.device_owners.pop(device_id, None)
        await self.broadcast_to_owner(
            owner_id,
            {
                "type": "device_status",
                "device_id": device_id,
                "online": False,
                "timestamp": int(time.time()),
            },
        )

    async def disconnect_device(self, device_id: str, reason: str = "Device unpaired") -> None:
        ws = self.device_sockets.pop(device_id, None)
        self.device_owners.pop(device_id, None)
        self.latest_frames.pop(device_id, None)
        if ws is not None:
            try:
                await ws.close(code=4003, reason=reason)
            except Exception:
                pass

    def register_client(self, owner_id: str, ws: WebSocket) -> None:
        self.client_sockets.setdefault(owner_id, set()).add(ws)

    def unregister_client(self, owner_id: str, ws: WebSocket) -> None:
        clients = self.client_sockets.get(owner_id)
        if not clients:
            return
        clients.discard(ws)
        if not clients:
            self.client_sockets.pop(owner_id, None)

    async def broadcast_to_owner(self, owner_id: str, message: dict[str, Any]) -> None:
        clients = list(self.client_sockets.get(owner_id, set()))
        if not clients:
            return
        stale: list[WebSocket] = []
        for ws in clients:
            try:
                await ws.send_json(message)
            except Exception:
                stale.append(ws)
        for ws in stale:
            self.unregister_client(owner_id, ws)

    async def handle_device_message(self, device_id: str, owner_id: str, data: dict[str, Any]) -> None:
        msg_type = str(data.get("type") or "")

        if msg_type == "telemetry":
            telemetry = data.get("telemetry") or {}
            capabilities = data.get("capabilities")
            self.db.update_device_telemetry(device_id, telemetry, capabilities)
            try:
                self.db.record_telemetry_point(device_id, telemetry)
            except Exception:
                pass
            await self.broadcast_to_owner(
                owner_id,
                {
                    "type": "telemetry",
                    "device_id": device_id,
                    "telemetry": telemetry,
                    "capabilities": capabilities,
                    "timestamp": int(time.time()),
                },
            )
            # Evaluate battery automations
            try:
                bat = telemetry.get("battery")
                if isinstance(bat, (int, float)) and bat >= 0:
                    now_ts = int(time.time())
                    for rule in self.db.list_automations(owner_id):
                        if not rule.get("enabled") or rule.get("trigger_type") != "battery_below":
                            continue
                        thresh = float(rule.get("trigger_value") or 15)
                        if bat <= thresh and (now_ts - int(rule.get("last_triggered") or 0)) > 600:
                            self.db.update_automation(owner_id, rule["id"], {"last_triggered": now_ts})
                            await self.broadcast_to_owner(
                                owner_id,
                                {
                                    "type": "automation_alert",
                                    "device_id": device_id,
                                    "rule_name": rule["name"],
                                    "message": f"{rule['name']}: Battery at {int(bat)}% (≤ {int(thresh)}%)",
                                },
                            )
                            if rule.get("action_type") == "get_location":
                                await self.send_command(owner_id, device_id, "get_location", {}, await_ack=False, skip_audit=True)
                            elif rule.get("action_type") == "low_brightness":
                                await self.send_command(owner_id, device_id, "set_system_toggle", {"toggle": "brightness", "value": 25}, await_ack=False, skip_audit=True)
            except Exception:
                pass

        elif msg_type == "location":
            loc_payload = data.get("location") or data
            if "lat" in loc_payload and "lon" in loc_payload:
                entry = self.db.record_location(device_id, loc_payload)
                await self.broadcast_to_owner(
                    owner_id,
                    {
                        "type": "location_update",
                        "device_id": device_id,
                        "location": entry,
                    },
                )
                # Evaluate geofence enter/exit alerts
                try:
                    import math
                    lat1, lon1 = float(entry["lat"]), float(entry["lon"])
                    for gf in self.db.list_geofences(owner_id, device_id):
                        if not gf.get("enabled"):
                            continue
                        lat2, lon2 = float(gf["lat"]), float(gf["lon"])
                        dlat = math.radians(lat2 - lat1)
                        dlon = math.radians(lon2 - lon1)
                        a = math.sin(dlat / 2) ** 2 + math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.sin(dlon / 2) ** 2
                        dist_m = 6371000.0 * 2 * math.atan2(math.sqrt(a), math.sqrt(max(0.0, 1 - a)))
                        inside = dist_m <= float(gf.get("radius_m") or 250)
                        new_state = "inside" if inside else "outside"
                        old_state = gf.get("last_state") or "unknown"
                        if old_state != new_state:
                            self.db.update_geofence(owner_id, gf["id"], {"last_state": new_state})
                            if old_state != "unknown":
                                await self.broadcast_to_owner(
                                    owner_id,
                                    {
                                        "type": "geofence_alert",
                                        "device_id": device_id,
                                        "zone": gf["name"],
                                        "state": new_state,
                                        "message": f"Geofence {gf['name']}: {'Entered' if inside else 'Exited'} zone ({int(dist_m)}m)",
                                    },
                                )
                                if inside and gf.get("auto_silent"):
                                    await self.send_command(owner_id, device_id, "set_ringer", {"mode": "vibrate"}, await_ack=False, skip_audit=True)
                except Exception:
                    pass

        elif msg_type == "screen_frame":
            frame_packet = {
                "type": "screen_frame",
                "device_id": device_id,
                "image": data.get("image", ""),
                "width": data.get("width", 0),
                "height": data.get("height", 0),
                "timestamp": data.get("timestamp", int(time.time() * 1000)),
            }
            self.latest_frames[device_id] = frame_packet
            await self.broadcast_to_owner(owner_id, frame_packet)

        elif msg_type == "camera_frame":
            await self.broadcast_to_owner(
                owner_id,
                {
                    "type": "camera_frame",
                    "device_id": device_id,
                    "image": data.get("image", ""),
                    "width": data.get("width", 0),
                    "height": data.get("height", 0),
                    "timestamp": data.get("timestamp", int(time.time() * 1000)),
                },
            )

        elif msg_type in ("ptt_start", "ptt_audio", "ptt_stop"):
            fwd = dict(data)
            fwd["device_id"] = device_id
            fwd["timestamp"] = int(time.time() * 1000)
            await self.broadcast_to_owner(owner_id, fwd)

        elif msg_type in ("ui_tree", "apps", "notifications", "social_messages", "social_message", "clipboard", "messages", "media_list", "files_list", "file_text", "cameras_list", "call_log", "contacts_list", "storage_stats"):
            await self.broadcast_to_owner(
                owner_id,
                {
                    "type": msg_type,
                    "device_id": device_id,
                    "data": data.get("data"),
                    "meta": data.get("meta"),
                    "timestamp": int(time.time()),
                },
            )

        elif msg_type == "command_result":
            cmd_id = str(data.get("cmd_id") or "")
            ok = bool(data.get("ok", True))
            log_id = self._ack_log_ids.pop(cmd_id, None)
            if log_id is not None:
                self.db.update_audit_log_status(log_id, "ok" if ok else "error")

            fut = self.pending_acks.pop(cmd_id, None)
            if fut is not None and not fut.done():
                fut.set_result(data)

            await self.broadcast_to_owner(
                owner_id,
                {
                    "type": "command_result",
                    "device_id": device_id,
                    "cmd_id": cmd_id,
                    "command": data.get("command", ""),
                    "ok": ok,
                    "message": data.get("message", ""),
                    "data": data.get("data"),
                },
            )

        elif msg_type == "pong":
            await self.broadcast_to_owner(
                owner_id,
                {
                    "type": "pong",
                    "device_id": device_id,
                    "timestamp": int(time.time()),
                },
            )

    async def send_command(
        self,
        owner_id: str,
        device_id: str,
        command: str,
        params: dict[str, Any] | None = None,
        await_ack: bool = False,
        timeout: float = 8.0,
        skip_audit: bool = False,
    ) -> dict[str, Any]:
        device = self.db.get_device(device_id)
        if not device or device["owner_id"] != owner_id:
            return {"ok": False, "error": "Device not found"}

        ws = self.device_sockets.get(device_id)
        if ws is None:
            return {"ok": False, "error": "Device is offline"}

        cmd_id = uuid.uuid4().hex[:12]
        payload = params or {}
        log_id = None
        if not skip_audit and command not in ("tap", "swipe", "ping"):
            audit_payload = dict(payload)
            if "passcode" in audit_payload:
                audit_payload["passcode"] = "***"
            log_id = self.db.add_audit_log(owner_id, device_id, command, audit_payload, "sent")
            self._ack_log_ids[cmd_id] = log_id

        envelope = {
            "type": "command",
            "cmd_id": cmd_id,
            "command": command,
            "params": payload,
        }

        fut: asyncio.Future[dict[str, Any]] | None = None
        if await_ack:
            loop = asyncio.get_running_loop()
            fut = loop.create_future()
            self.pending_acks[cmd_id] = fut

        try:
            await ws.send_json(envelope)
        except Exception as exc:
            self.pending_acks.pop(cmd_id, None)
            self._ack_log_ids.pop(cmd_id, None)
            if log_id is not None:
                self.db.update_audit_log_status(log_id, "failed")
            return {"ok": False, "error": f"Send failed: {exc}"}

        if not await_ack or fut is None:
            return {"ok": True, "cmd_id": cmd_id, "dispatched": True}

        try:
            result = await asyncio.wait_for(fut, timeout=timeout)
            return {
                "ok": bool(result.get("ok", True)),
                "cmd_id": cmd_id,
                "message": result.get("message", ""),
                "data": result.get("data"),
            }
        except asyncio.TimeoutError:
            self.pending_acks.pop(cmd_id, None)
            return {"ok": False, "cmd_id": cmd_id, "error": "Command timed out awaiting device response"}

    async def broadcast_command(
        self,
        owner_id: str,
        device_ids: list[str] | None,
        command: str,
        params: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        devices = self.db.list_devices(owner_id)
        target_ids = (
            [d["id"] for d in devices if d["id"] in set(device_ids)]
            if device_ids
            else [d["id"] for d in devices if self.is_online(d["id"])]
        )
        results: dict[str, Any] = {}
        for did in target_ids:
            results[did] = await self.send_command(owner_id, did, command, params, await_ack=False)
        return {"ok": True, "targets": len(target_ids), "results": results}

    async def relay_ptt_to_devices(
        self,
        owner_id: str,
        device_id: str,
        message: dict[str, Any],
    ) -> int:
        targets: list[tuple[str, WebSocket]] = []
        if device_id == "all" or bool(message.get("broadcast")):
            for did, ws in list(self.device_sockets.items()):
                if self.device_owners.get(did) == owner_id:
                    targets.append((did, ws))
        else:
            if self.device_owners.get(device_id) == owner_id:
                ws = self.device_sockets.get(device_id)
                if ws is not None:
                    targets.append((device_id, ws))

        sent = 0
        for did, ws in targets:
            try:
                await ws.send_json(message)
                sent += 1
            except Exception:
                pass
        return sent

"""End-to-end tests for FleetPulse PC Controller API, auth, pairing, and multi-device WebSocket relay."""

from __future__ import annotations

import json
import os
import socket
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

import uvicorn
from websockets.sync.client import connect as ws_connect

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app.discovery import decrypt_endpoint_packet, encrypt_endpoint_packet
from app.main import create_app


def _find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


class FleetControllerTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        os.environ["FLEET_DATA_DIR"] = self._tmp.name
        os.environ["FLEET_DISABLE_TUNNEL"] = "1"
        self.port = _find_free_port()
        self.base_http = f"http://127.0.0.1:{self.port}"
        self.base_ws = f"ws://127.0.0.1:{self.port}"

        self.app = create_app(db_path=Path(self._tmp.name) / "test.db")
        config = uvicorn.Config(self.app, host="127.0.0.1", port=self.port, log_level="warning")
        self.server = uvicorn.Server(config)
        self.thread = threading.Thread(target=self.server.run, daemon=True)
        self.thread.start()

        deadline = time.time() + 8.0
        while time.time() < deadline:
            try:
                status, _ = self._http("GET", "/api/health")
                if status == 200:
                    return
            except Exception:
                time.sleep(0.1)
        raise RuntimeError("Test server failed to start")

    def tearDown(self) -> None:
        self.server.should_exit = True
        self.thread.join(timeout=5.0)
        self._tmp.cleanup()

    def _http(self, method: str, path: str, payload: dict | None = None, token: str | None = None) -> tuple[int, dict]:
        data = json.dumps(payload).encode("utf-8") if payload is not None else None
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        req = urllib.request.Request(f"{self.base_http}{path}", data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=5.0) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as err:
            return err.code, json.loads(err.read().decode("utf-8"))

    def _register_and_login(self, email: str = "admin@fleet.local", password: str = "secret123") -> str:
        status, body = self._http(
            "POST",
            "/api/auth/register",
            {"email": email, "name": "Admin", "password": password},
        )
        self.assertEqual(status, 200, body)
        return body["token"]

    def test_auth_and_pairing_code_flow(self) -> None:
        token = self._register_and_login()

        st, pair_data = self._http("POST", "/api/pairing/create", {"device_label": "Pixel 9"}, token=token)
        self.assertEqual(st, 200)
        self.assertEqual(len(pair_data["code"]), 6)
        self.assertTrue(len(pair_data["qr_base64"]) > 50)

        st2, dev_data = self._http(
            "POST",
            "/api/pairing/redeem",
            {
                "code": pair_data["code"],
                "device_name": "Pixel 9",
                "model": "Pixel 9",
                "manufacturer": "Google",
                "android_version": "15",
            },
        )
        self.assertEqual(st2, 200, dev_data)
        self.assertTrue(dev_data["device_token"])
        self.assertTrue(dev_data["discovery_secret"])

        # Reusing the same 1-time code must fail
        st_reuse, _ = self._http("POST", "/api/pairing/redeem", {"code": pair_data["code"]})
        self.assertEqual(st_reuse, 400)

        st_list, list_data = self._http("GET", "/api/devices", token=token)
        self.assertEqual(st_list, 200)
        self.assertEqual(len(list_data["devices"]), 1)
        self.assertEqual(list_data["devices"][0]["name"], "Pixel 9")

        # Admin link QR / 6-digit code flow for Android Admin App
        st_adm, adm_pair = self._http("POST", "/api/admin/pair/create", {}, token=token)
        self.assertEqual(st_adm, 200, adm_pair)
        self.assertEqual(len(adm_pair["code"]), 6)
        st_red, adm_session = self._http("POST", "/api/admin/pair/redeem", {"code": adm_pair["code"]})
        self.assertEqual(st_red, 200, adm_session)
        self.assertTrue(adm_session["token"])
        self.assertTrue(adm_session["discovery_secret"])
        # One-time admin code cannot be reused
        st_red2, _ = self._http("POST", "/api/admin/pair/redeem", {"code": adm_pair["code"]})
        self.assertEqual(st_red2, 400)

    def test_discovery_packet_encrypt_and_tamper_rejection(self) -> None:
        secret = "0123456789abcdef" * 4
        pkt = encrypt_endpoint_packet(secret, {"public_url": "https://abc.trycloudflare.com", "local_urls": [], "ts": 12345})
        decoded = decrypt_endpoint_packet(secret, pkt)
        self.assertIsNotNone(decoded)
        self.assertEqual(decoded["public_url"], "https://abc.trycloudflare.com")
        # Tampering or wrong secret must fail authentication
        self.assertIsNone(decrypt_endpoint_packet("f" * 64, pkt))
        parts = pkt.split(".")
        parts[2] = parts[2][:-2] + ("AA" if not parts[2].endswith("AA") else "BB")
        self.assertIsNone(decrypt_endpoint_packet(secret, ".".join(parts)))

    def test_direct_login_pair_and_multi_device_ws_control(self) -> None:
        token = self._register_and_login("owner@fleet.local", "pass1234")

        _, d1 = self._http(
            "POST",
            "/api/device/login-pair",
            {
                "email": "owner@fleet.local",
                "password": "pass1234",
                "device_name": "Phone One",
                "model": "Galaxy S24",
                "manufacturer": "Samsung",
                "android_version": "15",
            },
        )
        _, d2 = self._http(
            "POST",
            "/api/device/login-pair",
            {
                "email": "owner@fleet.local",
                "password": "pass1234",
                "device_name": "Phone Two",
                "model": "Pixel 8",
                "manufacturer": "Google",
                "android_version": "14",
            },
        )

        with ws_connect(f"{self.base_ws}/ws/client?token={token}") as ws_pc, \
             ws_connect(f"{self.base_ws}/ws/device?token={d1['device_token']}") as ws_d1, \
             ws_connect(f"{self.base_ws}/ws/device?token={d2['device_token']}") as ws_d2:

            snapshot = json.loads(ws_pc.recv())
            self.assertEqual(snapshot["type"], "snapshot")
            self.assertEqual(len(snapshot["devices"]), 2)

            ws_d1.send(json.dumps({
                "type": "hello",
                "telemetry": {"battery": 84, "network_type": "Mobile Internet"},
                "capabilities": {"location": True, "accessibility": True},
            }))
            ws_d1.send(json.dumps({
                "type": "location",
                "location": {"lat": 37.422, "lon": -122.084, "accuracy": 8.5, "provider": "gps"},
            }))

            seen_types = []
            for _ in range(6):
                msg = json.loads(ws_pc.recv(timeout=3.0))
                seen_types.append(msg["type"])
                if "location_update" in seen_types:
                    break
            self.assertIn("location_update", seen_types)

            st_loc, loc_res = self._http("GET", f"/api/devices/{d1['device_id']}/locations", token=token)
            self.assertEqual(st_loc, 200)
            self.assertAlmostEqual(loc_res["locations"][0]["lat"], 37.422, places=3)

            ws_pc.send(json.dumps({
                "type": "command",
                "device_id": d1["device_id"],
                "command": "tap",
                "params": {"x": 0.5, "y": 0.5},
            }))
            cmd_d1 = json.loads(ws_d1.recv(timeout=3.0))
            self.assertEqual(cmd_d1["type"], "command")
            self.assertEqual(cmd_d1["command"], "tap")

            st_b, b_res = self._http(
                "POST",
                "/api/devices/broadcast",
                {"command": "ring", "params": {}},
                token=token,
            )
            self.assertEqual(st_b, 200)
            self.assertEqual(b_res["targets"], 2)
            self.assertEqual(json.loads(ws_d1.recv(timeout=3.0))["command"], "ring")
            self.assertEqual(json.loads(ws_d2.recv(timeout=3.0))["command"], "ring")

    def test_file_transfer_and_share_endpoints(self) -> None:
        token = self._register_and_login("files@fleet.local", "pass1234")
        _, d1 = self._http(
            "POST",
            "/api/device/login-pair",
            {
                "email": "files@fleet.local",
                "password": "pass1234",
                "device_name": "Media Phone",
            },
        )
        with ws_connect(f"{self.base_ws}/ws/client?token={token}") as ws_pc, \
             ws_connect(f"{self.base_ws}/ws/device?token={d1['device_token']}") as ws_d1:
            _ = json.loads(ws_pc.recv())  # snapshot

            # Device uploads a captured photo to PC
            boundary = "----FleetTestBoundary"
            body = (
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="kind"\r\n\r\nphoto_capture\r\n'
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="file"; filename="shot.jpg"\r\n'
                f"Content-Type: image/jpeg\r\n\r\n"
                f"FAKEJPEGDATA\r\n"
                f"--{boundary}--\r\n"
            ).encode("utf-8")
            req = urllib.request.Request(
                f"{self.base_http}/api/device/upload?token={d1['device_token']}",
                data=body,
                headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=5.0) as resp:
                up_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(up_res["ok"])

            # PC receives file_ready over WebSocket and can download it
            ready_msg = None
            for _ in range(4):
                m = json.loads(ws_pc.recv(timeout=3.0))
                if m["type"] == "file_ready":
                    ready_msg = m
                    break
            self.assertIsNotNone(ready_msg)
            with urllib.request.urlopen(
                f"{self.base_http}{ready_msg['url']}?token={token}",
                timeout=5.0,
            ) as dl:
                self.assertEqual(dl.read(), b"FAKEJPEGDATA")

            # PC shares a file to the device
            share_body = (
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="target_dir"\r\n\r\n/storage/emulated/0/Download\r\n'
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="file"; filename="notes.txt"\r\n'
                f"Content-Type: text/plain\r\n\r\n"
                f"hello phone\r\n"
                f"--{boundary}--\r\n"
            ).encode("utf-8")
            req_share = urllib.request.Request(
                f"{self.base_http}/api/devices/{d1['device_id']}/upload-to-device",
                data=share_body,
                headers={
                    "Content-Type": f"multipart/form-data; boundary={boundary}",
                    "Authorization": f"Bearer {token}",
                },
                method="POST",
            )
            with urllib.request.urlopen(req_share, timeout=5.0) as resp_s:
                s_res = json.loads(resp_s.read().decode("utf-8"))
            self.assertTrue(s_res["ok"])

            cmd = json.loads(ws_d1.recv(timeout=3.0))
            self.assertEqual(cmd["command"], "download_file")
            tid = cmd["params"]["transfer_id"]
            with urllib.request.urlopen(
                f"{self.base_http}/api/device/download/{tid}?token={d1['device_token']}",
                timeout=5.0,
            ) as dev_dl:
                self.assertEqual(dev_dl.read(), b"hello phone")


if __name__ == "__main__":
    unittest.main()

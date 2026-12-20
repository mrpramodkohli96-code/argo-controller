"""Encrypted endpoint discovery so paired Android devices automatically find the PC after restarts."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import secrets
import time
import urllib.request
from typing import Any


NTFY_BASE = "https://ntfy.sh"


def topic_for_secret(secret_hex: str) -> str:
    digest = hashlib.sha256(f"{secret_hex}:topic".encode("utf-8")).hexdigest()
    return f"fp-{digest[:24]}"


def _enc_key(secret_hex: str) -> bytes:
    return hashlib.sha256(f"{secret_hex}:enc".encode("utf-8")).digest()


def _mac_key(secret_hex: str) -> bytes:
    return hashlib.sha256(f"{secret_hex}:mac".encode("utf-8")).digest()


def _keystream(key: bytes, nonce: bytes, length: int) -> bytes:
    blocks = bytearray()
    counter = 0
    while len(blocks) < length:
        block = hashlib.sha256(key + nonce + counter.to_bytes(4, "big")).digest()
        blocks.extend(block)
        counter += 1
    return bytes(blocks[:length])


def encrypt_endpoint_packet(secret_hex: str, payload: dict[str, Any]) -> str:
    raw = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    nonce = secrets.token_bytes(16)
    stream = _keystream(_enc_key(secret_hex), nonce, len(raw))
    cipher = bytes(a ^ b for a, b in zip(raw, stream))
    mac_input = b"v1." + nonce + cipher
    sig = hmac.new(_mac_key(secret_hex), mac_input, hashlib.sha256).digest()
    return ".".join(
        [
            "v1",
            base64.urlsafe_b64encode(nonce).rstrip(b"=").decode("ascii"),
            base64.urlsafe_b64encode(cipher).rstrip(b"=").decode("ascii"),
            base64.urlsafe_b64encode(sig).rstrip(b"=").decode("ascii"),
        ]
    )


def _b64_pad(val: str) -> bytes:
    return base64.urlsafe_b64decode((val + "=" * (-len(val) % 4)).encode("ascii"))


def decrypt_endpoint_packet(secret_hex: str, token: str) -> dict[str, Any] | None:
    try:
        ver, nonce_b64, cipher_b64, sig_b64 = token.strip().split(".", 3)
        if ver != "v1":
            return None
        nonce = _b64_pad(nonce_b64)
        cipher = _b64_pad(cipher_b64)
        sig = _b64_pad(sig_b64)
    except Exception:
        return None

    expected_sig = hmac.new(_mac_key(secret_hex), b"v1." + nonce + cipher, hashlib.sha256).digest()
    if not hmac.compare_digest(sig, expected_sig):
        return None

    stream = _keystream(_enc_key(secret_hex), nonce, len(cipher))
    plain = bytes(a ^ b for a, b in zip(cipher, stream))
    try:
        data = json.loads(plain.decode("utf-8"))
        return data if isinstance(data, dict) else None
    except Exception:
        return None


def publish_endpoint(secret_hex: str, public_url: str, local_urls: list[str]) -> bool:
    if not secret_hex or not public_url:
        return False
    topic = topic_for_secret(secret_hex)
    packet = encrypt_endpoint_packet(
        secret_hex,
        {
            "public_url": public_url.rstrip("/"),
            "local_urls": local_urls,
            "ts": int(time.time()),
        },
    )
    req = urllib.request.Request(
        f"{NTFY_BASE}/{topic}",
        data=packet.encode("utf-8"),
        headers={"Content-Type": "text/plain", "Title": "fp"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=8.0) as resp:
            return 200 <= resp.status < 300
    except Exception:
        return False


def fetch_latest_endpoint(secret_hex: str) -> dict[str, Any] | None:
    if not secret_hex:
        return None
    topic = topic_for_secret(secret_hex)
    req = urllib.request.Request(f"{NTFY_BASE}/{topic}/json?poll=1&since=all", method="GET")
    try:
        with urllib.request.urlopen(req, timeout=8.0) as resp:
            body = resp.read().decode("utf-8", errors="replace")
    except Exception:
        return None

    latest: dict[str, Any] | None = None
    for line in body.splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            evt = json.loads(line)
        except Exception:
            continue
        if evt.get("event") != "message":
            continue
        decoded = decrypt_endpoint_packet(secret_hex, str(evt.get("message") or ""))
        if decoded and (latest is None or int(decoded.get("ts", 0)) >= int(latest.get("ts", 0))):
            latest = decoded
    return latest

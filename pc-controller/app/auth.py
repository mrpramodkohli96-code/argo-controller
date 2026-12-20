"""Password hashing and HMAC-SHA256 signed token authentication."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import secrets
import time
from typing import Any

from .config import get_secret_key

PBKDF2_ITERATIONS = 200_000


def _b64url_encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(data: str) -> bytes:
    padding = "=" * (-len(data) % 4)
    return base64.urlsafe_b64decode((data + padding).encode("ascii"))


def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt,
        PBKDF2_ITERATIONS,
    )
    return f"pbkdf2_sha256${PBKDF2_ITERATIONS}${_b64url_encode(salt)}${_b64url_encode(digest)}"


def verify_password(password: str, stored_hash: str) -> bool:
    try:
        scheme, iter_str, salt_b64, digest_b64 = stored_hash.split("$", 3)
        if scheme != "pbkdf2_sha256":
            return False
        iterations = int(iter_str)
        salt = _b64url_decode(salt_b64)
        expected = _b64url_decode(digest_b64)
    except (ValueError, TypeError):
        return False

    actual = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt,
        iterations,
    )
    return hmac.compare_digest(actual, expected)


def create_token(payload: dict[str, Any], expires_in_sec: int | None = None) -> str:
    header = {"alg": "HS256", "typ": "JWT"}
    body = dict(payload)
    now = int(time.time())
    body.setdefault("iat", now)
    if expires_in_sec is not None:
        body["exp"] = now + expires_in_sec

    header_seg = _b64url_encode(json.dumps(header, separators=(",", ":")).encode("utf-8"))
    body_seg = _b64url_encode(json.dumps(body, separators=(",", ":")).encode("utf-8"))
    signing_input = f"{header_seg}.{body_seg}".encode("ascii")
    sig = hmac.new(get_secret_key(), signing_input, hashlib.sha256).digest()
    return f"{header_seg}.{body_seg}.{_b64url_encode(sig)}"


def verify_token(token: str) -> dict[str, Any] | None:
    if not token or token.count(".") != 2:
        return None
    header_seg, body_seg, sig_seg = token.split(".", 2)
    signing_input = f"{header_seg}.{body_seg}".encode("ascii")
    expected_sig = hmac.new(get_secret_key(), signing_input, hashlib.sha256).digest()
    try:
        actual_sig = _b64url_decode(sig_seg)
    except Exception:
        return None
    if not hmac.compare_digest(actual_sig, expected_sig):
        return None
    try:
        payload = json.loads(_b64url_decode(body_seg).decode("utf-8"))
    except Exception:
        return None
    if not isinstance(payload, dict):
        return None
    exp = payload.get("exp")
    if isinstance(exp, (int, float)) and time.time() > exp:
        return None
    return payload

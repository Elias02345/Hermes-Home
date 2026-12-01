"""Who may talk to this server: the administrator (password), the Hermes plugin (shared secret), paired displays (ticket)."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import sys
import time
from pathlib import Path

_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
IDLE, ABSOLUTE = 24 * 3600, 30 * 24 * 3600
MIN_PASSWORD = 10


def write_private(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as h:
        h.write(text)
    os.replace(tmp, path)


def shared_secret(data: Path) -> bytes:
    s = os.environ.get("VOICE_SECRET", "").strip()
    if not s:
        f = data / "secrets" / "voice.key"
        if not f.exists():
            write_private(f, secrets.token_urlsafe(48))
        s = f.read_text().strip()
    if len(s) < 32:
        sys.exit("VOICE_SECRET is shorter than 32 characters; refusing to start.")
    return s.encode()


def mac(key: bytes, context: str, *parts: str) -> str:
    return hmac.new(key, "|".join((context, *parts)).encode(), hashlib.sha256).hexdigest()


def same(a: str, b: str) -> bool:
    return hmac.compare_digest(a.encode(), b.encode())


def check_ticket(key: bytes, ticket: str, nonce: str, signature: str) -> str | None:
    """The plugin vouches for a paired device key, the display proves it owns that key. Returns the device id or None."""
    from cryptography.exceptions import InvalidSignature, UnsupportedAlgorithm
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.hazmat.primitives.serialization import load_der_public_key
    try:
        body, tag = ticket.split(".")
        if not same(mac(key, "home-voice-v1", body), tag):
            return None
        claims = json.loads(base64.urlsafe_b64decode(body))
        if claims["exp"] < time.time():
            return None
        der = base64.b64decode(claims["key"], validate=True)
        pub = load_der_public_key(der)
        if not isinstance(pub, ec.EllipticCurvePublicKey) or pub.curve.name != "secp256r1":
            return None
        pub.verify(base64.b64decode(signature, validate=True), b"home-display-v1|voice|" + nonce.encode(), ec.ECDSA(hashes.SHA256()))
        return hashlib.sha256(der).hexdigest()[:20]
    except (InvalidSignature, UnsupportedAlgorithm, ValueError, KeyError, TypeError, AttributeError):
        return None


class Limiter:
    """Slows guessing down, per address and overall."""

    def __init__(self, per_ip: int = 5, overall: int = 40, window: float = 300):
        self.per_ip, self.overall, self.window = per_ip, overall, window
        self.fails: list[tuple[float, str]] = []

    def blocked(self, ip: str) -> bool:
        now = time.monotonic()
        self.fails = [x for x in self.fails if now - x[0] < self.window]
        return len(self.fails) >= self.overall or sum(1 for x in self.fails if x[1] == ip) >= self.per_ip

    def fail(self, ip: str) -> None:
        self.fails.append((time.monotonic(), ip))


class Admin:
    """One administrator password, scrypt hashed in /data/web.json. Sessions live in memory only."""

    def __init__(self, data: Path):
        self.file, self.code_file = data / "web.json", data / "secrets" / "setup.code"
        self.sessions: dict[str, list[float]] = {}
        self.stamp = 0

    def configured(self) -> bool:
        return self.file.exists()

    def setup_code(self) -> str:
        """Readable only with access to the host; proves that the first visitor is the owner."""
        if not self.code_file.exists():
            c = "".join(secrets.choice(_ALPHABET) for _ in range(12))
            write_private(self.code_file, f"{c[:4]}-{c[4:8]}-{c[8:]}")
        return self.code_file.read_text().strip()

    def check_code(self, code: str) -> bool:
        return same(self.setup_code().replace("-", ""), code.strip().upper().replace("-", ""))

    @staticmethod
    def _hash(password: str, salt: bytes) -> str:
        return hashlib.scrypt(password.encode(), salt=salt, n=2 ** 15, r=8, p=1, maxmem=64 << 20).hex()

    def set_password(self, password: str) -> None:
        salt = secrets.token_bytes(16)
        write_private(self.file, json.dumps({"salt": salt.hex(), "hash": self._hash(password, salt)}))
        self.code_file.unlink(missing_ok=True)
        self.sessions.clear()

    def check_password(self, password: str) -> bool:
        try:
            x = json.loads(self.file.read_text())
            return same(self._hash(password, bytes.fromhex(x["salt"])), x["hash"])
        except (OSError, ValueError, KeyError):
            return False

    def login(self) -> str:
        token = secrets.token_urlsafe(32)
        now = time.time()
        self.sessions[hashlib.sha256(token.encode()).hexdigest()] = [now, now]
        return token

    def valid(self, token: str) -> bool:
        if not self.configured():
            self.sessions.clear()  # the password was reset on the host
            return False
        s = self.sessions.get(hashlib.sha256(token.encode()).hexdigest())
        now = time.time()
        if not s or now - s[1] > IDLE or now - s[0] > ABSOLUTE:
            return False
        s[1] = now
        return True

    def logout(self, token: str, everywhere: bool) -> None:
        if everywhere:
            self.sessions.clear()
        else:
            self.sessions.pop(hashlib.sha256(token.encode()).hexdigest(), None)

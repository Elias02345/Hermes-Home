"""Tickets for the optional voice server: they vouch for a paired device key and are useless without that key."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import time

TTL = 24 * 3600


def ticket(secret: str, public_key: str) -> str:
    if len(secret) < 32:
        raise ValueError("HOMEDISPLAY_VOICE_SECRET must have at least 32 characters")
    body = base64.urlsafe_b64encode(json.dumps({"key": public_key, "exp": int(time.time()) + TTL}).encode()).decode()
    return body + "." + hmac.new(secret.encode(), b"home-voice-v1|" + body.encode(), hashlib.sha256).hexdigest()

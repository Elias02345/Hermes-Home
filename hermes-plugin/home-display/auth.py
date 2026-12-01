"""Device identity: P-256 key from the Android Keystore; the id is derived from the key itself."""

from __future__ import annotations

import base64
import hashlib

from cryptography.exceptions import InvalidSignature, UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import load_der_public_key

CONTEXT = b"home-display-v1|"


def device_id(public_key_b64: str) -> str:
    return hashlib.sha256(base64.b64decode(public_key_b64, validate=True)).hexdigest()[:20]


def verify(public_key_b64: str, nonce: str, signature_b64: str) -> bool:
    try:
        key = load_der_public_key(base64.b64decode(public_key_b64, validate=True))
        if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
            return False
        key.verify(base64.b64decode(signature_b64, validate=True), CONTEXT + nonce.encode(),
                   ec.ECDSA(hashes.SHA256()))
        return True
    except (InvalidSignature, UnsupportedAlgorithm, ValueError, TypeError):
        return False

"""Record hash + device signature checks (spec §8, §10.2).

The phone sends the record as the exact UTF-8 string it hashed and signed, so the server never
re-serialises JSON (Kotlin and Python format floats differently).
"""
import base64
import hashlib

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def load_public_key(pem: str):
    key = serialization.load_pem_public_key(pem.encode())
    if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
        raise ValueError("device key must be EC P-256")
    return key


def verify(record: str, record_hash: str, signature_b64: str, public_key_pem: str) -> str | None:
    """-> None if valid, else the reason."""
    data = record.encode("utf-8")
    if sha256_hex(data) != record_hash:
        return "hash mismatch"
    try:
        load_public_key(public_key_pem).verify(base64.b64decode(signature_b64), data, ec.ECDSA(hashes.SHA256()))
    except (InvalidSignature, ValueError):
        return "bad signature"
    return None

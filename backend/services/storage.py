"""Frame storage behind presigned PUT URLs (spec §10).

STORAGE=s3: real presigned URLs for any S3-compatible store (Cloudflare R2, MinIO); needs boto3
and S3_BUCKET / S3_ENDPOINT / AWS credentials in the environment.
STORAGE=local (default): files under LOCAL_STORAGE_DIR, uploaded through this API's own
/uploads/{key} route with an HMAC-signed, expiring URL. Same contract for the phone.
"""
import hashlib
import hmac
import os
import time
from pathlib import Path

from services.auth import SECRET as _SECRET

SECRET = _SECRET.encode()

MODE = os.environ.get("STORAGE", "local")
LOCAL_DIR = Path(os.environ.get("LOCAL_STORAGE_DIR", "./object-store"))
PUBLIC_BASE = os.environ.get("PUBLIC_BASE_URL", "http://localhost:8000")
TTL = 3600


def _s3(public=False):
    import boto3
    # Presigned URLs must use a host the phone can reach (S3_PUBLIC_ENDPOINT), not the in-cluster one.
    ep = (public and os.environ.get("S3_PUBLIC_ENDPOINT")) or os.environ.get("S3_ENDPOINT")
    return boto3.client("s3", endpoint_url=ep), os.environ["S3_BUCKET"]


def _sig(key: str, exp: int) -> str:
    return hmac.new(SECRET, f"{key}:{exp}".encode(), hashlib.sha256).hexdigest()


def presign_put(key: str) -> str:
    if MODE == "s3":
        c, b = _s3(public=True)
        return c.generate_presigned_url("put_object", Params={"Bucket": b, "Key": key}, ExpiresIn=TTL)
    exp = int(time.time()) + TTL
    return f"{PUBLIC_BASE}/uploads/{key}?exp={exp}&sig={_sig(key, exp)}"


def check_local_sig(key: str, exp: int, sig: str) -> bool:
    return exp >= time.time() and hmac.compare_digest(sig, _sig(key, exp))


def _path(key: str) -> Path:
    p = (LOCAL_DIR / key).resolve()
    if LOCAL_DIR.resolve() not in p.parents:
        raise ValueError("bad key")
    return p


def put_local(key: str, data: bytes):
    p = _path(key)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes(data)


def read(key: str) -> bytes | None:
    if MODE == "s3":
        c, b = _s3()
        try:
            return c.get_object(Bucket=b, Key=key)["Body"].read()
        except c.exceptions.NoSuchKey:
            return None
    p = _path(key)
    return p.read_bytes() if p.exists() else None


def delete(key: str):
    if MODE == "s3":
        c, b = _s3()
        c.delete_object(Bucket=b, Key=key)
    else:
        _path(key).unlink(missing_ok=True)

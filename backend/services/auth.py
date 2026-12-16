"""Phone OTP -> JWT, role-based (spec §10)."""
import hashlib
import hmac
import logging
import os
import secrets
from datetime import datetime, timedelta, timezone

import jwt

DEV_MODE = os.environ.get("DEV_MODE", "1") == "1"
SECRET = os.environ.get("JWT_SECRET") or ("dev-only-secret-" + "x" * 32 if DEV_MODE else None)
if not SECRET or len(SECRET) < 32:
    raise RuntimeError("set JWT_SECRET (32+ chars) when DEV_MODE=0")
OTP_TTL = timedelta(minutes=5)
OTP_MAX_ATTEMPTS = 5
TOKEN_TTL = timedelta(days=7)
ROLES = ("inspector", "fleet_owner", "supervisor", "admin")
log = logging.getLogger("tapetruth.auth")


def new_otp() -> str:
    return f"{secrets.randbelow(10**6):06d}"


def hash_otp(phone: str, code: str) -> str:
    return hmac.new(SECRET.encode(), f"{phone}:{code}".encode(), hashlib.sha256).hexdigest()


def send_sms(phone: str, code: str):
    # ponytail: logs the code; wire an SMS gateway (MSG91, Twilio) here for production.
    log.warning("OTP for %s: %s", phone, code)


def issue_token(user) -> str:
    exp = datetime.now(timezone.utc) + TOKEN_TTL
    return jwt.encode({"sub": user.id, "role": user.role, "org": user.org_id, "exp": exp}, SECRET, algorithm="HS256")


def decode_token(token: str) -> dict:
    return jwt.decode(token, SECRET, algorithms=["HS256"])

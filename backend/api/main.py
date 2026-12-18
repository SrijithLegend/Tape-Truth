"""Tape-Truth API (spec §10). Run: uvicorn api.main:app --reload  (from backend/)."""
import json
import os
from contextlib import asynccontextmanager
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Literal

from fastapi import Depends, FastAPI, HTTPException, Query, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, Field, ValidationError, field_validator
from sqlalchemy import func, select

from models import (ConfigDocument, Device, Inspection, Measurement, Organisation, OtpCode, Session, User,
                    Vehicle, init_db, now)
from services import auth, evidence, storage

SEED_CONFIG = Path(__file__).resolve().parents[1] / "config" / "latest.json"
SEVERITY = {"PASS": 0, "MARGINAL": 1, "RETAKE": 2, "FAIL": 3}   # mirrors :core:verdict
Verdict = Literal["PASS", "MARGINAL", "RETAKE", "FAIL"]


def seed():
    with Session() as db:
        if db.scalar(select(func.count()).select_from(ConfigDocument)) == 0:
            body = SEED_CONFIG.read_text()
            db.add(ConfigDocument(version=json.loads(body)["version"], body=body))
        phone = os.environ.get("ADMIN_PHONE")
        if phone and not db.scalar(select(User).where(User.phone == phone)):
            org = Organisation(name="Tape-Truth", kind="vendor")
            db.add(org); db.flush()
            db.add(User(phone=phone, name="Admin", role="admin", org_id=org.id))
        db.commit()


@asynccontextmanager
async def lifespan(_):
    init_db(); seed()
    yield


app = FastAPI(title="Tape-Truth API", version="1.0", lifespan=lifespan)
app.add_middleware(CORSMiddleware, allow_origins=os.environ.get("CORS_ORIGINS", "http://localhost:3000").split(","),
                   allow_methods=["*"], allow_headers=["*"])


def db_session():
    with Session() as db:
        yield db


def current_user(cred: HTTPAuthorizationCredentials | None = Depends(HTTPBearer(auto_error=False)), db=Depends(db_session)) -> User:
    if cred is None:
        raise HTTPException(401, "missing token")
    try:
        claims = auth.decode_token(cred.credentials)
    except Exception:
        raise HTTPException(401, "invalid token")
    user = db.get(User, claims["sub"])
    if user is None:
        raise HTTPException(401, "unknown user")
    return user


def require(*roles):
    def dep(user: User = Depends(current_user)):
        if user.role not in roles:
            raise HTTPException(403, "forbidden for role " + user.role)
        return user
    return dep


def utc(dt: datetime | None) -> datetime | None:
    """SQLite returns stored UTC times without an offset; say so, or clients read them as local time."""
    return dt.replace(tzinfo=timezone.utc) if dt is not None and dt.tzinfo is None else dt


def norm_plate(p: str) -> str:
    return "".join(p.split()).upper()


# ---- auth ------------------------------------------------------------------------------

class OtpRequest(BaseModel):
    phone: str = Field(pattern=r"^\+?[0-9]{10,15}$")


class OtpVerify(OtpRequest):
    code: str = Field(pattern=r"^[0-9]{6}$")


@app.post("/auth/otp/request")
def otp_request(body: OtpRequest, db=Depends(db_session)):
    resp = {"sent": True}
    # Same answer for unknown numbers, so the endpoint can't be used to enumerate users.
    if db.scalar(select(User).where(User.phone == body.phone)):
        old = db.get(OtpCode, body.phone)
        live = old is not None and old.expires_at.replace(tzinfo=timezone.utc) >= now()
        if live and old.attempts >= auth.OTP_MAX_ATTEMPTS:
            return resp   # locked until the old code expires: asking again must not reset the guess count
        code = auth.new_otp()
        # ponytail: no per-number resend cooldown (SMS cost); add one, or rate-limit at the gateway, before going live.
        db.merge(OtpCode(phone=body.phone, code_hash=auth.hash_otp(body.phone, code),
                         expires_at=now() + auth.OTP_TTL, attempts=old.attempts if live else 0))
        db.commit()
        auth.send_sms(body.phone, code)
        if auth.DEV_MODE:
            resp["dev_code"] = code
    return resp


@app.post("/auth/otp/verify")
def otp_verify(body: OtpVerify, db=Depends(db_session)):
    otp = db.get(OtpCode, body.phone)
    if otp is None or otp.expires_at.replace(tzinfo=timezone.utc) < now() or otp.attempts >= auth.OTP_MAX_ATTEMPTS:
        raise HTTPException(401, "code expired, request a new one")
    if otp.code_hash != auth.hash_otp(body.phone, body.code):
        otp.attempts += 1; db.commit()
        raise HTTPException(401, "wrong code")
    db.delete(otp)
    user = db.scalar(select(User).where(User.phone == body.phone))
    db.commit()
    return {"token": auth.issue_token(user), "user": {"id": user.id, "role": user.role, "org_id": user.org_id, "name": user.name}}


# ---- admin -----------------------------------------------------------------------------

class OrgIn(BaseModel):
    name: str
    kind: Literal["rto", "fleet", "mill", "vendor"]


class UserIn(BaseModel):
    phone: str = Field(pattern=r"^\+?[0-9]{10,15}$")
    name: str = ""
    role: Literal["inspector", "fleet_owner", "supervisor", "admin"]
    org_id: str


@app.post("/admin/orgs")
def create_org(body: OrgIn, _=Depends(require("admin")), db=Depends(db_session)):
    o = Organisation(**body.model_dump()); db.add(o); db.commit()
    return {"id": o.id}


@app.post("/admin/users")
def create_user(body: UserIn, admin: User = Depends(require("admin", "supervisor")), db=Depends(db_session)):
    if admin.role == "supervisor" and (body.org_id != admin.org_id or body.role in ("admin", "supervisor")):
        raise HTTPException(403, "supervisors add inspectors to their own org only")
    if db.get(Organisation, body.org_id) is None:
        raise HTTPException(404, "org not found")
    if db.scalar(select(User).where(User.phone == body.phone)):
        raise HTTPException(409, "phone already registered")
    u = User(**body.model_dump()); db.add(u); db.commit()
    return {"id": u.id}


class VehicleIn(BaseModel):
    owner_org_id: str | None


@app.put("/vehicles/{plate}")
def set_vehicle_owner(plate: str, body: VehicleIn, _=Depends(require("admin")), db=Depends(db_session)):
    v = db.merge(Vehicle(plate=norm_plate(plate), owner_org_id=body.owner_org_id)); db.commit()
    return {"plate": v.plate, "owner_org_id": v.owner_org_id}


# ---- devices ---------------------------------------------------------------------------

class DeviceIn(BaseModel):
    model: str
    public_key_pem: str


@app.post("/devices")
def register_device(body: DeviceIn, user: User = Depends(current_user), db=Depends(db_session)):
    try:
        evidence.load_public_key(body.public_key_pem)
    except Exception:
        raise HTTPException(422, "public_key_pem must be an EC P-256 public key")
    d = Device(user_id=user.id, **body.model_dump()); db.add(d); db.commit()
    return {"device_id": d.id}


@app.delete("/devices/{device_id}")
def revoke_device(device_id: str, user: User = Depends(current_user), db=Depends(db_session)):
    d = db.get(Device, device_id)
    owner = d and db.get(User, d.user_id)
    if d is None or not (d.user_id == user.id or user.role == "admin" or (user.role == "supervisor" and owner.org_id == user.org_id)):
        raise HTTPException(404, "device not found")
    d.revoked_at = d.revoked_at or now(); db.commit()
    return {"revoked_at": utc(d.revoked_at)}


# ---- config & cards --------------------------------------------------------------------

def latest_config(db) -> dict:
    doc = db.scalars(select(ConfigDocument).order_by(ConfigDocument.created_at.desc())).first()
    return json.loads(doc.body)


@app.get("/config/latest")
def config_latest(db=Depends(db_session)):
    return latest_config(db)


@app.post("/config")
def publish_config(body: dict, _=Depends(require("admin")), db=Depends(db_session)):
    for k in ("version", "thresholds", "measure", "device_profiles", "card_batches"):
        if k not in body:
            raise HTTPException(422, f"missing {k}")
    if db.get(ConfigDocument, body["version"]):
        raise HTTPException(409, "version exists; config versions are immutable")
    db.add(ConfigDocument(version=body["version"], body=json.dumps(body))); db.commit()
    return {"version": body["version"]}


@app.get("/cards/{batch_id}")
def card_status(batch_id: str, db=Depends(db_session)):
    b = next((b for b in latest_config(db)["card_batches"] if b["batch_id"] == batch_id), None)
    if b is None:
        return {"batch_id": batch_id, "valid": False, "reason": "unknown"}
    expired = date.fromisoformat(b["expires_on"]) < date.today()
    return {**b, "valid": not expired, "reason": "expired" if expired else None}


# ---- inspections -----------------------------------------------------------------------

class MeasurementRec(BaseModel):
    id: str
    side: Literal["rear", "left", "right"]
    tape_colour: Literal["white", "yellow", "red"]
    card_batch_id: str
    ratio: float | None = None
    est_ra: float | None = None
    verdict: Verdict
    frame_off_sha256: str = Field(pattern=r"^[0-9a-f]{64}$")
    frame_on_sha256: str = Field(pattern=r"^[0-9a-f]{64}$")


class InspectionRec(BaseModel, extra="allow"):   # extra = capture settings, pose, gates, etc.
    id: str
    device_id: str
    inspector_id: str
    plate_number: str
    lat: float | None = Field(None, ge=-90, le=90)
    lng: float | None = Field(None, ge=-180, le=180)
    captured_at: datetime
    threshold_version: str
    overall_verdict: Verdict
    corrects: str | None = None
    measurements: list[MeasurementRec] = Field(min_length=1, max_length=3)

    @field_validator("measurements")
    @classmethod
    def unique_sides(cls, v):
        if len({m.side for m in v}) != len(v):
            raise ValueError("one measurement per side")
        return v


class InspectionUpload(BaseModel):
    record: str
    record_hash: str
    signature: str
    device_id: str


def frame_keys(insp_id, m_id):
    return f"inspections/{insp_id}/{m_id}/off.pgm", f"inspections/{insp_id}/{m_id}/on.pgm"


def upload_urls(insp: Inspection):
    return {m.id: {"off": storage.presign_put(m.frame_off_key), "on": storage.presign_put(m.frame_on_key)}
            for m in insp.measurements}


@app.post("/inspections")
def create_inspection(body: InspectionUpload, user: User = Depends(require("inspector", "supervisor", "admin")), db=Depends(db_session)):
    dev = db.get(Device, body.device_id)
    if dev is None or dev.user_id != user.id:
        raise HTTPException(403, "device not registered to this user")
    if dev.revoked_at is not None:
        raise HTTPException(403, "device revoked")
    if (why := evidence.verify(body.record, body.record_hash, body.signature, dev.public_key_pem)):
        raise HTTPException(422, f"record rejected: {why}")
    try:
        rec = InspectionRec.model_validate_json(body.record)
    except ValidationError as e:
        raise HTTPException(422, f"record invalid: {e.errors()[:3]}")
    if rec.device_id != dev.id or rec.inspector_id != user.id:
        raise HTTPException(422, "record device/inspector does not match the uploader")
    if rec.overall_verdict != max((m.verdict for m in rec.measurements), key=SEVERITY.__getitem__):
        raise HTTPException(422, "overall_verdict is not the worst side verdict")

    existing = db.get(Inspection, rec.id)
    if existing:   # duplicate upload (retry after a dropped response): idempotent
        if existing.record_hash != body.record_hash:
            raise HTTPException(409, "inspection id exists with different content; records are append-only")
        return {"id": existing.id, "status": existing.status, "server_received_at": utc(existing.server_received_at),
                "upload_urls": upload_urls(existing) if existing.status != "COMPLETE" else {}}
    if rec.corrects and db.get(Inspection, rec.corrects) is None:
        raise HTTPException(422, "corrected record not found")

    plate = norm_plate(rec.plate_number)
    if db.get(Vehicle, plate) is None:
        db.add(Vehicle(plate=plate))
    insp = Inspection(id=rec.id, record=body.record, record_hash=body.record_hash, device_signature=body.signature,
                      device_id=dev.id, inspector_id=user.id, org_id=user.org_id, plate_number=plate,
                      # UTC: SQLite drops offsets, so mixed +05:30/UTC times would sort and filter hours off.
                      lat=rec.lat, lng=rec.lng, captured_at=rec.captured_at.astimezone(timezone.utc),
                      overall_verdict=rec.overall_verdict,
                      threshold_version=rec.threshold_version, corrects_id=rec.corrects)
    for m in rec.measurements:
        off_k, on_k = frame_keys(rec.id, m.id)
        insp.measurements.append(Measurement(
            id=m.id, side=m.side, tape_colour=m.tape_colour, ratio=m.ratio, est_ra=m.est_ra, verdict=m.verdict,
            card_batch_id=m.card_batch_id, frame_off_key=off_k, frame_on_key=on_k,
            frame_off_sha256=m.frame_off_sha256, frame_on_sha256=m.frame_on_sha256))
    db.add(insp); db.commit()
    return {"id": insp.id, "status": insp.status, "server_received_at": utc(insp.server_received_at), "upload_urls": upload_urls(insp)}


@app.put("/uploads/{key:path}")
async def local_upload(key: str, exp: int, sig: str, request: Request):
    if storage.MODE != "local" or not storage.check_local_sig(key, exp, sig):
        raise HTTPException(403, "bad or expired upload URL")
    storage.put_local(key, await request.body())
    return {"stored": key}


@app.post("/inspections/{insp_id}/complete")
def complete_inspection(insp_id: str, user: User = Depends(current_user), db=Depends(db_session)):
    insp = db.get(Inspection, insp_id)
    if insp is None or insp.inspector_id != user.id:
        raise HTTPException(404, "not found")
    problems = []
    for m in insp.measurements:
        for key, want in ((m.frame_off_key, m.frame_off_sha256), (m.frame_on_key, m.frame_on_sha256)):
            data = storage.read(key)
            if data is None:
                problems.append(f"{key}: missing")
            elif evidence.sha256_hex(data) != want:
                problems.append(f"{key}: hash mismatch")
    if problems:
        raise HTTPException(409, {"problems": problems})
    insp.status = "COMPLETE"; db.commit()
    return {"id": insp.id, "status": insp.status}


def scoped(q, user: User):
    if user.role == "admin":
        return q
    if user.role == "supervisor":
        return q.where(Inspection.org_id == user.org_id)
    if user.role == "inspector":
        return q.where(Inspection.inspector_id == user.id)
    return q.join(Vehicle, Vehicle.plate == Inspection.plate_number).where(Vehicle.owner_org_id == user.org_id)


def summary(i: Inspection):
    return {"id": i.id, "plate_number": i.plate_number, "lat": i.lat, "lng": i.lng, "captured_at": utc(i.captured_at),
            "overall_verdict": i.overall_verdict, "threshold_version": i.threshold_version, "status": i.status,
            "signature_ok": i.signature_ok, "disputed": i.disputed, "corrects_id": i.corrects_id,
            "server_received_at": utc(i.server_received_at),
            "measurements": [{"side": m.side, "tape_colour": m.tape_colour, "est_ra": m.est_ra, "ratio": m.ratio,
                              "verdict": m.verdict, "card_batch_id": m.card_batch_id} for m in i.measurements]}


@app.get("/inspections")
def list_inspections(user: User = Depends(current_user), db=Depends(db_session),
                     plate: str | None = None, verdict: Verdict | None = None,
                     from_: datetime | None = Query(None, alias="from"), to: datetime | None = None,
                     bbox: str | None = Query(None, description="minLng,minLat,maxLng,maxLat"),
                     limit: int = Query(200, le=1000), offset: int = 0):
    q = scoped(select(Inspection), user)
    if plate:
        q = q.where(Inspection.plate_number == norm_plate(plate))
    if verdict:
        q = q.where(Inspection.overall_verdict == verdict)
    if from_:
        q = q.where(Inspection.captured_at >= from_)
    if to:
        q = q.where(Inspection.captured_at <= to)
    if bbox:
        try:
            x0, y0, x1, y1 = map(float, bbox.split(","))
        except ValueError:
            raise HTTPException(422, "bbox = minLng,minLat,maxLng,maxLat")
        q = q.where(Inspection.lng.between(x0, x1), Inspection.lat.between(y0, y1))
    rows = db.scalars(q.order_by(Inspection.captured_at.desc()).limit(limit).offset(offset)).all()
    return [summary(i) for i in rows]


@app.get("/inspections/{insp_id}")
def get_inspection(insp_id: str, user: User = Depends(current_user), db=Depends(db_session)):
    i = db.scalars(scoped(select(Inspection), user).where(Inspection.id == insp_id)).first()
    if i is None:
        raise HTTPException(404, "not found")
    return {**summary(i), "record": json.loads(i.record), "record_hash": i.record_hash}


@app.post("/inspections/{insp_id}/dispute")
def mark_disputed(insp_id: str, user: User = Depends(require("supervisor", "admin")), db=Depends(db_session)):
    i = db.scalars(scoped(select(Inspection), user).where(Inspection.id == insp_id)).first()
    if i is None:
        raise HTTPException(404, "not found")
    i.disputed = True; db.commit()   # status flag only; the signed record is never touched
    return {"id": i.id, "disputed": True}


@app.get("/vehicles/{plate}/history")
def vehicle_history(plate: str, user: User = Depends(current_user), db=Depends(db_session)):
    rows = db.scalars(scoped(select(Inspection), user).where(Inspection.plate_number == norm_plate(plate))
                      .order_by(Inspection.captured_at.desc())).all()
    return {"plate": norm_plate(plate), "inspections": [summary(i) for i in rows]}


@app.get("/stats/summary")
def stats(user: User = Depends(current_user), db=Depends(db_session), days: int = Query(30, le=3650)):
    since = now() - timedelta(days=days)
    q = scoped(select(Inspection.overall_verdict, func.count()), user).where(Inspection.captured_at >= since)
    counts = dict(db.execute(q.group_by(Inspection.overall_verdict)).all())
    total = sum(counts.values())
    return {"days": days, "total": total, "by_verdict": counts,
            "failure_rate": (counts.get("FAIL", 0) / total) if total else None}

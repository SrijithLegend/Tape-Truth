"""SQLAlchemy models (spec §9). Inspections are append-only: no code path updates record content.

ponytail: lat/lng are plain indexed floats with bbox filtering; move to a PostGIS geography
column when road/radius queries ("failures on NH-44") are needed. The compose file already
runs a PostGIS image.
"""
import os
import uuid
from datetime import datetime, timezone

from sqlalchemy import (Boolean, DateTime, Float, ForeignKey, Integer, String, Text, create_engine)
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column, relationship, sessionmaker

DATABASE_URL = os.environ.get("DATABASE_URL", "sqlite:///./tapetruth.db")
engine = create_engine(DATABASE_URL, connect_args={"check_same_thread": False} if DATABASE_URL.startswith("sqlite") else {})
Session = sessionmaker(engine, expire_on_commit=False)


def now():
    return datetime.now(timezone.utc)


def uid():
    return str(uuid.uuid4())


class Base(DeclarativeBase):
    pass


class Organisation(Base):
    __tablename__ = "organisation"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uid)
    name: Mapped[str] = mapped_column(String(200))
    kind: Mapped[str] = mapped_column(String(30))        # rto | fleet | mill | vendor


class User(Base):
    __tablename__ = "app_user"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uid)
    phone: Mapped[str] = mapped_column(String(20), unique=True)
    name: Mapped[str] = mapped_column(String(200), default="")
    role: Mapped[str] = mapped_column(String(20))        # inspector | fleet_owner | supervisor | admin
    org_id: Mapped[str] = mapped_column(ForeignKey("organisation.id"))


class OtpCode(Base):
    __tablename__ = "otp_code"
    phone: Mapped[str] = mapped_column(String(20), primary_key=True)
    code_hash: Mapped[str] = mapped_column(String(64))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    attempts: Mapped[int] = mapped_column(Integer, default=0)


class Device(Base):
    __tablename__ = "device"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uid)
    user_id: Mapped[str] = mapped_column(ForeignKey("app_user.id"))
    model: Mapped[str] = mapped_column(String(100))
    public_key_pem: Mapped[str] = mapped_column(Text)
    registered_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=now)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class Vehicle(Base):
    __tablename__ = "vehicle"
    plate: Mapped[str] = mapped_column(String(20), primary_key=True)
    owner_org_id: Mapped[str | None] = mapped_column(ForeignKey("organisation.id"), nullable=True)


class ConfigDocument(Base):
    __tablename__ = "config_document"
    version: Mapped[str] = mapped_column(String(50), primary_key=True)
    body: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=now)


class Inspection(Base):
    __tablename__ = "inspection"
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    record: Mapped[str] = mapped_column(Text)                    # exact signed bytes (UTF-8)
    record_hash: Mapped[str] = mapped_column(String(64))
    device_signature: Mapped[str] = mapped_column(Text)          # base64 DER ECDSA
    device_id: Mapped[str] = mapped_column(ForeignKey("device.id"))
    inspector_id: Mapped[str] = mapped_column(ForeignKey("app_user.id"))
    org_id: Mapped[str] = mapped_column(ForeignKey("organisation.id"))
    plate_number: Mapped[str] = mapped_column(String(20), ForeignKey("vehicle.plate"), index=True)
    lat: Mapped[float | None] = mapped_column(Float, index=True, nullable=True)
    lng: Mapped[float | None] = mapped_column(Float, index=True, nullable=True)
    captured_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    overall_verdict: Mapped[str] = mapped_column(String(10), index=True)
    threshold_version: Mapped[str] = mapped_column(String(50))
    corrects_id: Mapped[str | None] = mapped_column(ForeignKey("inspection.id"), nullable=True)
    server_received_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=now)
    status: Mapped[str] = mapped_column(String(20), default="AWAITING_FRAMES")   # -> COMPLETE
    signature_ok: Mapped[bool] = mapped_column(Boolean, default=True)
    disputed: Mapped[bool] = mapped_column(Boolean, default=False)
    frames_purged_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    measurements: Mapped[list["Measurement"]] = relationship(back_populates="inspection", order_by="Measurement.side")


class Measurement(Base):
    __tablename__ = "measurement"
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    inspection_id: Mapped[str] = mapped_column(ForeignKey("inspection.id"), index=True)
    side: Mapped[str] = mapped_column(String(10))                # rear | left | right
    tape_colour: Mapped[str] = mapped_column(String(10))
    ratio: Mapped[float | None] = mapped_column(Float, nullable=True)
    est_ra: Mapped[float | None] = mapped_column(Float, nullable=True)
    verdict: Mapped[str] = mapped_column(String(10))
    card_batch_id: Mapped[str] = mapped_column(String(50))
    frame_off_key: Mapped[str] = mapped_column(String(300))
    frame_on_key: Mapped[str] = mapped_column(String(300))
    frame_off_sha256: Mapped[str] = mapped_column(String(64))
    frame_on_sha256: Mapped[str] = mapped_column(String(64))
    inspection: Mapped[Inspection] = relationship(back_populates="measurements")


def init_db():
    Base.metadata.create_all(engine)

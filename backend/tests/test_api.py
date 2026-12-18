"""Run: cd backend && python -m pytest -q"""
import base64
import hashlib
import json
import os
import sys
import uuid
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))


@pytest.fixture()
def env(tmp_path, monkeypatch):
    monkeypatch.setenv("DATABASE_URL", f"sqlite:///{tmp_path / 't.db'}")
    monkeypatch.setenv("LOCAL_STORAGE_DIR", str(tmp_path / "store"))
    monkeypatch.setenv("PUBLIC_BASE_URL", "http://testserver")
    monkeypatch.setenv("ADMIN_PHONE", "+910000000001")
    for m in [m for m in sys.modules if m.split(".")[0] in ("api", "models", "services", "workers")]:
        del sys.modules[m]
    from fastapi.testclient import TestClient
    from api.main import app
    with TestClient(app) as c:
        yield c


def login(c, phone):
    code = c.post("/auth/otp/request", json={"phone": phone}).json()["dev_code"]
    tok = c.post("/auth/otp/verify", json={"phone": phone, "code": code}).json()["token"]
    return {"Authorization": f"Bearer {tok}"}


def keypair():
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    k = ec.generate_private_key(ec.SECP256R1())
    pem = k.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo).decode()
    return k, pem


def sign(k, record: str):
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import ec
    data = record.encode()
    return hashlib.sha256(data).hexdigest(), base64.b64encode(k.sign(data, ec.ECDSA(hashes.SHA256()))).decode()


@pytest.fixture()
def world(env):
    c = env
    admin = login(c, "+910000000001")
    rto = c.post("/admin/orgs", json={"name": "RTO A", "kind": "rto"}, headers=admin).json()["id"]
    fleet = c.post("/admin/orgs", json={"name": "Fleet F", "kind": "fleet"}, headers=admin).json()["id"]
    c.post("/admin/users", json={"phone": "+910000000002", "role": "inspector", "org_id": rto}, headers=admin)
    c.post("/admin/users", json={"phone": "+910000000003", "role": "fleet_owner", "org_id": fleet}, headers=admin)
    insp = login(c, "+910000000002")
    k, pem = keypair()
    dev = c.post("/devices", json={"model": "synth", "public_key_pem": pem}, headers=insp).json()["device_id"]
    me = c.get("/inspections", headers=insp)   # warm
    assert me.status_code == 200
    from models import Session, User
    with Session() as db:
        uid = db.query(User).filter_by(phone="+910000000002").one().id
    return dict(c=c, admin=admin, insp=insp, fleet_org=fleet, k=k, dev=dev, uid=uid)


FRAME_OFF, FRAME_ON = b"off-bytes", b"on-bytes"


def make_record(w, verdicts=("PASS", "FAIL"), plate="KA 01 AB 1234", **over):
    ms = [{"id": str(uuid.uuid4()), "side": s, "tape_colour": "white", "card_batch_id": "DEV-0001", "ratio": 0.5,
           "est_ra": 250.0, "verdict": v, "frame_off_sha256": hashlib.sha256(FRAME_OFF).hexdigest(),
           "frame_on_sha256": hashlib.sha256(FRAME_ON).hexdigest(), "pose": {"distance_mm": 1740}}
          for s, v in zip(("rear", "left", "right"), verdicts)]
    sev = {"PASS": 0, "MARGINAL": 1, "RETAKE": 2, "FAIL": 3}
    rec = {"id": str(uuid.uuid4()), "device_id": w["dev"], "inspector_id": w["uid"], "plate_number": plate,
           "lat": 12.97, "lng": 77.59, "captured_at": "2027-01-10T09:30:00+00:00", "threshold_version": "thresholds-2027.01",
           "overall_verdict": max(verdicts, key=sev.get), "measurements": ms}
    rec.update(over)
    return json.dumps(rec, sort_keys=True, separators=(",", ":"))


def upload(w, record, key=None):
    h, s = sign(key or w["k"], record)
    return w["c"].post("/inspections", json={"record": record, "record_hash": h, "signature": s, "device_id": w["dev"]}, headers=w["insp"])


def put_frames(c, urls):
    for u in urls.values():
        assert c.put(u["off"].replace("http://testserver", ""), content=FRAME_OFF).status_code == 200
        assert c.put(u["on"].replace("http://testserver", ""), content=FRAME_ON).status_code == 200


def test_full_round_trip(world):
    w, c = world, world["c"]
    rec = make_record(w)
    r = upload(w, rec)
    assert r.status_code == 200, r.text
    body = r.json()
    assert c.post(f"/inspections/{body['id']}/complete", headers=w["insp"]).status_code == 409   # frames missing
    put_frames(c, body["upload_urls"])
    assert c.post(f"/inspections/{body['id']}/complete", headers=w["insp"]).json()["status"] == "COMPLETE"
    # duplicate upload is idempotent
    assert upload(w, rec).json()["id"] == body["id"]
    got = c.get(f"/inspections/{body['id']}", headers=w["insp"]).json()
    assert got["overall_verdict"] == "FAIL" and got["plate_number"] == "KA01AB1234" and got["record_hash"]
    from workers.jobs import reverify_signatures
    assert reverify_signatures() == 0


def test_tamper_rejected(world):
    w = world
    rec = make_record(w)
    h, s = sign(w["k"], rec)
    tampered = rec.replace('"FAIL"', '"PASS"', 1)
    r = w["c"].post("/inspections", json={"record": tampered, "record_hash": h, "signature": s, "device_id": w["dev"]}, headers=w["insp"])
    assert r.status_code == 422 and "hash mismatch" in r.text
    h2 = hashlib.sha256(tampered.encode()).hexdigest()   # attacker recomputes the hash, can't re-sign
    r = w["c"].post("/inspections", json={"record": tampered, "record_hash": h2, "signature": s, "device_id": w["dev"]}, headers=w["insp"])
    assert r.status_code == 422 and "bad signature" in r.text
    other, _ = keypair()
    assert "bad signature" in upload(w, rec, key=other).text


def test_frame_tamper_blocks_completion(world):
    w, c = world, world["c"]
    body = upload(w, make_record(w)).json()
    urls = body["upload_urls"]
    first = next(iter(urls.values()))
    c.put(first["off"].replace("http://testserver", ""), content=b"swapped")
    assert "hash mismatch" in c.post(f"/inspections/{body['id']}/complete", headers=w["insp"]).text


def test_record_rules(world):
    w = world
    assert upload(w, make_record(w, overall_verdict="PASS")).status_code == 422          # not worst side
    assert upload(w, make_record(w, inspector_id="someone-else")).status_code == 422
    rec = make_record(w)
    upload(w, rec)
    changed = json.loads(rec); changed["plate_number"] = "XX"
    assert upload(w, json.dumps(changed)).status_code == 409                             # append-only
    assert upload(w, make_record(w, corrects=json.loads(rec)["id"])).status_code == 200  # correction = new record


def test_revoked_device(world):
    w, c = world, world["c"]
    assert c.delete(f"/devices/{w['dev']}", headers=w["admin"]).status_code == 200
    assert upload(w, make_record(w)).status_code == 403


def test_role_scoping_and_queries(world):
    w, c = world, world["c"]
    upload(w, make_record(w, plate="KA01AB1234"))
    upload(w, make_record(w, verdicts=("PASS",), plate="MH12ZZ9999", lat=19.0, lng=72.8))
    c.put("/vehicles/KA01AB1234", json={"owner_org_id": w["fleet_org"]}, headers=w["admin"])
    owner = login(c, "+910000000003")
    seen = c.get("/inspections", headers=owner).json()
    assert [i["plate_number"] for i in seen] == ["KA01AB1234"]
    assert c.get("/vehicles/MH12ZZ9999/history", headers=owner).json()["inspections"] == []
    assert c.post("/inspections", json={}, headers=owner).status_code in (403, 422)
    q = lambda **p: c.get("/inspections", params=p, headers=w["admin"]).json()
    assert len(q()) == 2
    assert [i["plate_number"] for i in q(verdict="PASS")] == ["MH12ZZ9999"]
    assert [i["plate_number"] for i in q(bbox="77,12,78,13")] == ["KA01AB1234"]
    assert len(q(**{"from": "2027-01-01T00:00:00Z", "to": "2027-02-01T00:00:00Z"})) == 2
    assert q(**{"from": "2027-02-01T00:00:00Z"}) == []
    assert c.get("/stats/summary", params={"days": 3650}, headers=w["admin"]).json()["by_verdict"] == {"FAIL": 1, "PASS": 1}


def test_auth_and_config(world):
    c = world["c"]
    assert c.get("/inspections").status_code == 401
    assert "dev_code" not in c.post("/auth/otp/request", json={"phone": "+919999999999"}).json()
    c.post("/auth/otp/request", json={"phone": "+910000000002"})
    for _ in range(5):
        c.post("/auth/otp/verify", json={"phone": "+910000000002", "code": "000000"})
    assert c.post("/auth/otp/verify", json={"phone": "+910000000002", "code": "000000"}).status_code == 401
    cfg = c.get("/config/latest").json()
    assert cfg["thresholds"]["version"] == "thresholds-2027.01"
    assert c.get("/cards/DEV-0001").json()["valid"] is True
    assert c.get("/cards/NOPE").json() == {"batch_id": "NOPE", "valid": False, "reason": "unknown"}
    assert c.post("/config", json={**cfg}, headers=world["admin"]).status_code == 409
    assert c.post("/config", json={**cfg, "version": "v2"}, headers=world["insp"]).status_code == 403
    assert c.post("/config", json={**cfg, "version": "v2"}, headers=world["admin"]).status_code == 200
    assert c.get("/config/latest").json()["version"] == "v2"


def test_upload_url_signature(world):
    c = world["c"]
    assert c.put("/uploads/inspections/x/y/off.pgm?exp=9999999999&sig=bad", content=b"x").status_code == 403


def test_retention_purge(world, monkeypatch):
    w, c = world, world["c"]
    body = upload(w, make_record(w, captured_at="2020-01-01T00:00:00+00:00")).json()
    put_frames(c, body["upload_urls"])
    disputed = upload(w, make_record(w, captured_at="2020-01-01T00:00:00+00:00")).json()
    c.post(f"/inspections/{disputed['id']}/dispute", headers=w["admin"])
    from workers.jobs import purge_old_frames
    from services import storage
    assert purge_old_frames() == 1
    assert storage.read(f"inspections/{body['id']}/{next(iter(body['upload_urls']))}/off.pgm") is None


def test_otp_resend_keeps_guess_count(world):
    c, phone = world["c"], "+910000000002"
    c.post("/auth/otp/request", json={"phone": phone})
    for _ in range(4):
        c.post("/auth/otp/verify", json={"phone": phone, "code": "000000"})
    code = c.post("/auth/otp/request", json={"phone": phone}).json()["dev_code"]   # resend: still 4 used
    c.post("/auth/otp/verify", json={"phone": phone, "code": "000000"})               # 5th wrong guess: locked
    assert "dev_code" not in c.post("/auth/otp/request", json={"phone": phone}).json()
    assert c.post("/auth/otp/verify", json={"phone": phone, "code": code}).status_code == 401


def test_times_stored_utc(world):
    r = upload(world, make_record(world, captured_at="2027-01-10T09:30:00+05:30")).json()
    got = world["c"].get(f"/inspections/{r['id']}", headers=world["insp"]).json()
    from datetime import datetime
    assert datetime.fromisoformat(got["captured_at"]) == datetime.fromisoformat("2027-01-10T04:00:00+00:00")
    assert datetime.fromisoformat(got["server_received_at"]).tzinfo is not None

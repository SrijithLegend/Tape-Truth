"""Fill a dev backend with signed demo inspections, sent through the API exactly like the phone sends them.

    ADMIN_PHONE=+910000000001 uvicorn api.main:app     # backend, in another terminal
    python seed_demo.py [base_url]                     # default http://127.0.0.1:8000

Needs DEV_MODE (the default; the OTP comes back in the response). Safe to re-run: each run adds 14 more inspections
by "Demo Inspector" (+910000000009) in "Demo RTO", leaving your real users alone.
"""
import base64, hashlib, json, os, random, sys, uuid
from datetime import datetime, timedelta, timezone

import httpx
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8000"
ADMIN, DEMO = os.environ.get("ADMIN_PHONE", "+910000000001"), "+910000000009"
c = httpx.Client(base_url=BASE)


def login(phone):
    code = c.post("/auth/otp/request", json={"phone": phone}).json().get("dev_code")
    if code is None:
        return None   # unknown number, or the server isn't in DEV_MODE
    return {"Authorization": "Bearer " + c.post("/auth/otp/verify", json={"phone": phone, "code": code}).json()["token"]}


admin = login(ADMIN) or sys.exit(f"Can't sign in as {ADMIN}: start the backend with DEV_MODE=1 and ADMIN_PHONE set.")
insp = login(DEMO)
if insp is None:
    org = c.post("/admin/orgs", json={"name": "Demo RTO", "kind": "rto"}, headers=admin).json()["id"]
    c.post("/admin/users", json={"phone": DEMO, "name": "Demo Inspector", "role": "inspector", "org_id": org},
           headers=admin).raise_for_status()
    insp = login(DEMO)

key = ec.generate_private_key(ec.SECP256R1())
pem = key.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo).decode()
dev = c.post("/devices", json={"model": "Demo phone", "public_key_pem": pem}, headers=insp).json()["device_id"]
me = json.loads(base64.urlsafe_b64decode(insp["Authorization"].split(".")[1] + "=="))["sub"]

rules = {"white": 250, "yellow": 170, "red": 65}   # matches config/latest.json thresholds
band = {"white": 40, "yellow": 30, "red": 12}
sev = {"PASS": 0, "MARGINAL": 1, "RETAKE": 2, "FAIL": 3}
spots = [(12.97, 77.59), (13.03, 77.55), (12.92, 77.62), (13.10, 77.40), (12.85, 77.66), (13.20, 77.70)]   # around Bengaluru
ist = timezone(timedelta(hours=5, minutes=30))
start = datetime.now(ist).replace(minute=0, second=0, microsecond=0) - timedelta(days=14)

for n in range(14):
    ms = []
    for side, col in (("rear", "red"), ("left", "yellow"), ("right", "yellow")):
        ra = rules[col] * random.uniform(0.75, 2.2)
        v = "PASS" if ra >= rules[col] + band[col] else "MARGINAL" if ra >= rules[col] - band[col] else "FAIL"
        off, on = f"off{n}{side}{uuid.uuid4()}".encode(), f"on{n}{side}{uuid.uuid4()}".encode()
        ms.append(dict(id=str(uuid.uuid4()), side=side, tape_colour=col, card_batch_id="DEV-0001", ratio=ra / 500,
                       est_ra=ra, verdict=v, frame_off_sha256=hashlib.sha256(off).hexdigest(),
                       frame_on_sha256=hashlib.sha256(on).hexdigest(), _f=(off, on)))
    lat, lng = random.choice(spots)
    rec = dict(id=str(uuid.uuid4()), device_id=dev, inspector_id=me,
               plate_number=f"KA{random.randint(1, 53):02d}{random.choice('ABCDEFGHJKMN')}{random.choice('ABCDEFGHJKMN')}{random.randint(1000, 9999)}",
               lat=lat + random.uniform(-.02, .02), lng=lng + random.uniform(-.02, .02),
               captured_at=(start + timedelta(days=n, hours=random.randint(0, 8))).isoformat(),
               threshold_version="thresholds-2027.01", overall_verdict=max((m["verdict"] for m in ms), key=sev.get),
               measurements=[{k: v for k, v in m.items() if k != "_f"} for m in ms])
    s = json.dumps(rec, sort_keys=True, separators=(",", ":"))
    sig = base64.b64encode(key.sign(s.encode(), ec.ECDSA(hashes.SHA256()))).decode()
    r = c.post("/inspections", json={"record": s, "record_hash": hashlib.sha256(s.encode()).hexdigest(),
                                     "signature": sig, "device_id": dev}, headers=insp)
    r.raise_for_status()
    r = r.json()
    for m in ms:
        u = r["upload_urls"][m["id"]]
        c.put(u["off"], content=m["_f"][0]).raise_for_status()
        c.put(u["on"], content=m["_f"][1]).raise_for_status()
    if n != 3:   # leave one with frames pending, so the dashboard shows that state too
        c.post(f"/inspections/{r['id']}/complete", headers=insp).raise_for_status()

print("Seeded 14 inspections.", c.get("/stats/summary?days=30", headers=admin).json())

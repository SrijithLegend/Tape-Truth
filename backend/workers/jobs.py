"""Background jobs (spec §10, §11). Run: python -m workers.jobs  (from backend/; loops hourly).

- reverify_signatures: re-check every stored record against its device key; flags tampering
  in the DB (signature_ok = False) rather than deleting anything.
- purge_old_frames: DPDP retention. Deletes raw frames older than RETENTION_DAYS unless the
  record is disputed. The signed record and frame hashes stay, so the verdict stays auditable.

Card expiry needs no job: validity is computed from expires_on at lookup time.
ponytail: re-measuring flagged records from frames is not automated; run
validation/analysis on the stored frames by hand when a dispute needs it.
"""
import logging
import os
import time
from datetime import timedelta

from sqlalchemy import select

from models import Device, Inspection, Session, now
from services import evidence, storage

RETENTION_DAYS = int(os.environ.get("RETENTION_DAYS", "180"))
log = logging.getLogger("tapetruth.jobs")


def reverify_signatures() -> int:
    bad = 0
    with Session() as db:
        for i in db.scalars(select(Inspection)):
            dev = db.get(Device, i.device_id)
            ok = evidence.verify(i.record, i.record_hash, i.device_signature, dev.public_key_pem) is None
            if ok != i.signature_ok:
                i.signature_ok = ok
                log.warning("inspection %s signature_ok -> %s", i.id, ok)
            bad += not ok
        db.commit()
    return bad


def purge_old_frames() -> int:
    cutoff = now() - timedelta(days=RETENTION_DAYS)
    n = 0
    with Session() as db:
        q = select(Inspection).where(Inspection.captured_at < cutoff, Inspection.disputed.is_(False),
                                     Inspection.frames_purged_at.is_(None))
        for i in db.scalars(q):
            for m in i.measurements:
                storage.delete(m.frame_off_key); storage.delete(m.frame_on_key)
            i.frames_purged_at = now(); n += 1
        db.commit()
    return n


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO)
    while True:
        log.info("reverify: %d bad, purge: %d inspections", reverify_signatures(), purge_old_frames())
        time.sleep(3600)

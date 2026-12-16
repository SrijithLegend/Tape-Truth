"""Phase 0 desktop analysis: lab captures + retroreflectometer readings -> exit-criterion report.

    python analyze.py DATASET_DIR [--config ../../backend/config/latest.json] [--out results.csv]

DATASET_DIR holds one folder per capture, as written by validation/capture-app:
    <sample_id>/meta.json            {"model", "focal_px", "captured_at", "raw": bool, ...}
    <sample_id>/off.pgm, on.pgm      8-bit luma (YUV path; what the lab and inspection apps write)   or
    <sample_id>/off.png, on.png      8-bit luma   or
    <sample_id>/off_raw.png, on_raw.png   16-bit Bayer mosaic (RAW path)
plus DATASET_DIR/readings.csv with columns: sample_id, meter_ra, colour, batch_id

Exit criterion (spec §12): per phone, pass/fail agrees with the meter on every sample, the
pairwise ranking matches the meter, and Pearson r > 0.8.
"""
import argparse
import csv
import json
import sys
from datetime import date, datetime
from itertools import combinations
from pathlib import Path

import cv2
import numpy as np

from tapetruth import measure as M, verdict as V

HERE = Path(__file__).resolve().parent


def load_config(path):
    c = json.loads(Path(path).read_text())
    profiles = {p["model"]: M.DeviceProfile(**p) for p in c["device_profiles"]}
    batches = {b["batch_id"]: M.CardBatch(b["batch_id"], b["patch_ra"], date.fromisoformat(b["expires_on"]))
               for b in c["card_batches"]}
    return profiles, batches, M.MeasureConfig(**c["measure"]), V.ThresholdSet(c["thresholds"]["version"], c["thresholds"]["rules"])


def detect(codes, white_level):
    img8 = np.clip(codes.astype(np.float64) / white_level * 255, 0, 255).astype(np.uint8)
    det = cv2.aruco.ArucoDetector(cv2.aruco.getPredefinedDictionary(cv2.aruco.DICT_4X4_50), cv2.aruco.DetectorParameters())
    corners, ids, _ = det.detectMarkers(img8)
    return {} if ids is None else {int(i): c.reshape(4, 2) for i, c in zip(ids.ravel(), corners)}


def load_frames(d, meta):
    if meta.get("raw"):
        def rd(n):
            a = cv2.imread(str(d / n), cv2.IMREAD_UNCHANGED).astype(np.float64)
            h, w = (a.shape[0] // 2) * 2, (a.shape[1] // 2) * 2
            # ponytail: 2x2 bin of the Bayer mosaic as luminance; per-channel if colour matters.
            return a[:h, :w].reshape(h // 2, 2, w // 2, 2).mean(axis=(1, 3))
        return rd("off_raw.png"), rd("on_raw.png"), meta["focal_px"] / 2
    ext = "pgm" if (d / "off.pgm").exists() else "png"
    rd = lambda n: cv2.imread(str(d / f"{n}.{ext}"), cv2.IMREAD_GRAYSCALE)
    return rd("off"), rd("on"), meta["focal_px"]


def pearson(a, b):
    return float(np.corrcoef(a, b)[0, 1]) if len(a) > 2 else float("nan")


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("dataset", type=Path)
    ap.add_argument("--config", default=HERE.parents[1] / "backend" / "config" / "latest.json")
    ap.add_argument("--out", type=Path)
    a = ap.parse_args(argv)
    profiles, batches, cfg, ts = load_config(a.config)

    rows = []
    for r in csv.DictReader(open(a.dataset / "readings.csv", newline="")):
        d = a.dataset / r["sample_id"]
        meta = json.loads((d / "meta.json").read_text())
        p = profiles.get(meta["model"])
        if p is None:
            print(f"{r['sample_id']}: device {meta['model']!r} not calibrated, skipped", file=sys.stderr)
            continue
        off, on, focal = load_frames(d, meta)
        cap = M.Capture(off, on, detect(on, p.white_level), detect(off, p.white_level), focal,
                        datetime.fromisoformat(meta["captured_at"]).date(), batches.get(r["batch_id"]))
        m = M.measure(cap, p, cfg)
        meter = float(r["meter_ra"])
        rows.append({
            "sample_id": r["sample_id"], "phone": meta["model"], "colour": r["colour"], "meter_ra": meter,
            "est_ra": m.est_ra, "ratio": m.ratio, "failures": "|".join(m.failures),
            "verdict": V.evaluate(m.failures, m.est_ra, r["colour"], ts)[0],
            "meter_verdict": V.evaluate([], meter, r["colour"], ts)[0],
            "distance_mm": m.distance_mm, "tilt_deg": m.tilt_deg,
        })

    out = a.out or a.dataset / "results.csv"
    if rows:
        with open(out, "w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0]))
            w.writeheader(); w.writerows(rows)

    all_ok = bool(rows)
    for phone in sorted({r["phone"] for r in rows}):
        rs = [r for r in rows if r["phone"] == phone and r["est_ra"] is not None and not r["failures"]]
        retakes = sum(1 for r in rows if r["phone"] == phone) - len(rs)
        pf = all((r["verdict"] == "FAIL") == (r["meter_verdict"] == "FAIL") for r in rs)
        rank = all((x["est_ra"] - y["est_ra"]) * (x["meter_ra"] - y["meter_ra"]) > 0
                   for x, y in combinations(rs, 2) if x["meter_ra"] != y["meter_ra"])
        r = pearson([x["est_ra"] for x in rs], [x["meter_ra"] for x in rs])
        ok = bool(rs) and pf and rank and r > 0.8
        all_ok &= ok
        print(f"{phone}: n={len(rs)} retakes={retakes} pass/fail-agree={pf} ranking={rank} r={r:.3f} -> {'PASS' if ok else 'FAIL'}")
    print(f"Phase 0 exit criterion: {'MET' if all_ok else 'NOT MET'}  (results: {out})")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())

"""Regenerate validation/datasets/golden/cases.json from the Python core.

The Kotlin :core:measure test replays these and must match within tolerance, so the lab and
the app compute the same numbers (spec §2). Run after any intentional change to the math.
"""
import base64
import json
from dataclasses import asdict
from datetime import date
from pathlib import Path

import numpy as np

from tapetruth import measure as M, synth

OUT = Path(__file__).resolve().parents[1] / "datasets" / "golden" / "cases.json"
P = M.DeviceProfile("synth", 10.0, False, 0, 255, synth.GAMMA_CURVE)
CFG = M.MeasureConfig()

CASES = {
    "clean_pass": dict(),
    "noisy_dim_tape": dict(tape_r=0.15, noise=0.01, seed=3),
    "hand_shake": dict(shift=(0, 6)),
    "tap_vertical": dict(tape_rect=(60, 110, 80, 170), tap=(70, 150)),
    "sun_glare": dict(torch=2.0),
}


def b64(a):
    return base64.b64encode(np.ascontiguousarray(a, np.uint8).tobytes()).decode()


def num(v):
    return None if v is None else float(v)


def main():
    out = []
    for name, kw in CASES.items():
        tap = kw.pop("tap", None)
        off, on, mon, moff = synth.render(**kw)
        side = np.mean([np.hypot(*(c[(k + 1) % 4] - c[k])) for c in mon.values() for k in range(4)])
        f = float(M.target_distance_mm(P, CFG) * side / 30)
        batch = M.CardBatch("GOLD-1", 500.0, date(2028, 1, 1))
        m = M.measure(M.Capture(off, on, mon, moff, f, date(2027, 1, 1), batch, tap), P, CFG)
        out.append({
            "name": name,
            "width": off.shape[1], "height": off.shape[0],
            "off": b64(off), "on": b64(on),
            "markers_on": {str(k): v.tolist() for k, v in mon.items()},
            "markers_off": {str(k): v.tolist() for k, v in moff.items()},
            "focal_px": f, "captured_on": "2027-01-01", "tap": list(tap) if tap else None,
            "batch": {"batch_id": batch.batch_id, "patch_ra": batch.patch_ra, "expires_on": "2028-01-01"},
            "profile": asdict(P), "config": asdict(CFG),
            "expected": {
                "failures": m.failures, "tape_px": m.tape_px,
                **{k: num(getattr(m, k)) for k in ("distance_mm", "tilt_deg", "sharpness", "shift_px", "retro_signal",
                                                    "diffuse_ratio", "tape_signal", "ratio", "est_ra")},
            },
        })
        print(name, m.failures, m.ratio)
    OUT.write_text(json.dumps(out))


if __name__ == "__main__":
    main()

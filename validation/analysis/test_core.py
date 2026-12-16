"""Run: cd validation/analysis && python -m pytest -q"""
from dataclasses import replace
from datetime import date

import numpy as np
import pytest

from tapetruth import synth, verdict as V
from tapetruth import measure as M

P = M.DeviceProfile("synth", 10.0, False, 0, 255, synth.GAMMA_CURVE)
CFG = M.MeasureConfig()
BATCH = M.CardBatch("B1", 500.0, date(2028, 1, 1))


def run(focal_scale=1.0, batch=BATCH, drop=None, tap=None, **scene):
    off, on, mon, moff = synth.render(**scene)
    side = np.mean([np.hypot(*(c[(k + 1) % 4] - c[k])) for c in mon.values() for k in range(4)])
    f = M.target_distance_mm(P, CFG) * side / 30 * focal_scale
    if drop is not None:
        mon.pop(drop)
    return M.measure(M.Capture(off, on, mon, moff, f, date(2027, 1, 1), batch, tap), P, CFG)


@pytest.mark.parametrize("tape_r", [0.1, 0.25, 0.4, 0.7])
def test_ratio_tracks_truth(tape_r):
    m = run(tape_r=tape_r)
    assert m.ok, m.failures
    assert m.ratio == pytest.approx(tape_r, rel=0.05)
    assert m.est_ra == pytest.approx(m.ratio * 500.0)


def test_sunlight_cancels():
    assert run(ambient=0.05).ratio == pytest.approx(run(ambient=0.6).ratio, rel=0.05)


def test_ranking_preserved():
    ratios = [run(tape_r=r).ratio for r in (0.1, 0.2, 0.3, 0.5)]
    assert ratios == sorted(ratios)


def test_target_distance_example():   # spec §6.3: 1.0 cm offset, 0.33 deg -> ~1.74 m
    assert M.target_distance_mm(P, CFG) == pytest.approx(1736, abs=1)


@pytest.mark.parametrize("kw,code", [
    (dict(drop=2), "CARD_MISSING"),
    (dict(batch=None), "CARD_UNKNOWN"),
    (dict(batch=M.CardBatch("B0", 500.0, date(2026, 1, 1))), "CARD_EXPIRED"),
    (dict(focal_scale=1.5), "TOO_FAR"),
    (dict(focal_scale=0.6), "TOO_CLOSE"),
    (dict(card_quad=((40, 20), (110, 30), (108, 90), (38, 95))), "TILT"),
    (dict(shift=(0, 6)), "BLUR"),
    (dict(torch=2.0, retro_r=1.0), "SATURATED"),
    (dict(torch=0.005), "LOW_SIGNAL"),
    (dict(retro_r=0.03), "NO_RETRO"),
    (dict(tape_rect=(20, 120, 40, 130)), "COVERAGE"),
])
def test_gates(kw, code):
    m = run(**kw)
    assert code in m.failures, m.failures
    assert m.message


def test_tap_selects_strip():
    m = run(tape_rect=(60, 110, 80, 170), tap=(70, 150))   # vertical, aspect 3
    assert m.ok and m.ratio == pytest.approx(0.4, rel=0.05)


def test_verdict_edges():
    ts = V.ThresholdSet("t", {"white": {"min_ra": 250.0, "marginal_band": 25.0}})
    ev = lambda ra: V.evaluate([], ra, "white", ts)[0]
    assert [ev(x) for x in (275.0, 274.9, 250.0, 225.0, 224.9)] == ["PASS", "MARGINAL", "MARGINAL", "MARGINAL", "FAIL"]
    assert V.evaluate(["BLUR"], 999.0, "white", ts) == ("RETAKE", "BLUR")
    assert V.evaluate([], 300.0, "blue", ts) == ("RETAKE", "NO_RULE")
    assert V.overall(["PASS", "MARGINAL"]) == "MARGINAL"
    assert V.overall(["MARGINAL", "RETAKE"]) == "RETAKE"
    assert V.overall(["RETAKE", "FAIL", "PASS"]) == "FAIL"


def test_analyze_end_to_end(tmp_path):
    """Synthetic lab session through real ArUco detection -> exit criterion met."""
    import json, cv2, analyze
    quad = ((160, 80), (600, 100), (592, 380), (152, 360))
    rows = ["sample_id,meter_ra,colour,batch_id"]
    for i, r in enumerate((0.2, 0.35, 0.5, 0.65, 0.8)):
        off, on, mon, _ = synth.render(shape=(720, 960), card_quad=quad, tape_rect=(80, 480, 880, 560), tape_r=r)
        side = np.mean([np.hypot(*(c[(k + 1) % 4] - c[k])) for c in mon.values() for k in range(4)])
        d = tmp_path / f"s{i}"; d.mkdir()
        ext = "pgm" if i % 2 else "png"   # lab app writes PGM; PNG also accepted
        cv2.imwrite(str(d / f"off.{ext}"), off); cv2.imwrite(str(d / f"on.{ext}"), on)
        meta = {"model": "synth", "focal_px": M.target_distance_mm(P, CFG) * side / 30, "captured_at": "2027-01-05T10:00:00", "raw": False}
        (d / "meta.json").write_text(json.dumps(meta))
        rows.append(f"s{i},{r * 500 * 1.02},white,DEV-0001")   # meter reads 2% high
    (tmp_path / "readings.csv").write_text("\n".join(rows))
    assert analyze.main([str(tmp_path)]) == 0
    assert "s4" in (tmp_path / "results.csv").read_text()


def test_optical_blur_trips_gate():
    import cv2
    off, on, mon, moff = synth.render()
    on = cv2.GaussianBlur(on, (0, 0), 2.5)
    side = np.mean([np.hypot(*(c[(k + 1) % 4] - c[k])) for c in mon.values() for k in range(4)])
    f = M.target_distance_mm(P, CFG) * side / 30
    m = M.measure(M.Capture(off, on, mon, moff, f, date(2027, 1, 1), BATCH), P, CFG)
    assert "BLUR" in m.failures and m.sharpness < CFG.min_sharpness

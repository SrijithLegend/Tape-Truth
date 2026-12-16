"""Measurement core: Python twin of android :core:measure (spec §6).

Input is post-detection: raw frame codes plus ArUco marker corners. Marker detection itself
lives outside (cv2.aruco here, OpenCV on the phone) so both sides share only plain math.
Every numeric step here has a line-for-line Kotlin counterpart; validation/datasets/golden
pins them together.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from datetime import date

import numpy as np

from . import card

MESSAGES = {
    "CARD_MISSING": "Card not recognised — keep all 4 corner markers in view",
    "CARD_UNKNOWN": "Card not recognised",
    "CARD_EXPIRED": "Card expired",
    "TOO_FAR": "Move closer",
    "TOO_CLOSE": "Step back",
    "TILT": "Hold straighter",
    "BLUR": "Hold still",
    "SATURATED": "Too bright — step back",
    "LOW_SIGNAL": "Too much sunlight — shade the card or move closer",
    "NO_RETRO": "Card not reflecting — face the card square-on",
    "COVERAGE": "Move closer to the tape",
}


@dataclass(frozen=True)
class DeviceProfile:
    model: str
    flash_lens_offset_mm: float
    raw_supported: bool
    black_level: float
    white_level: float           # max code of the delivered format (255 for 8-bit YUV)
    gamma_curve: list            # [[encoded01, linear01], ...], ascending; ignored for RAW
    geometry_correction: float = 1.0
    version: int = 1


@dataclass(frozen=True)
class CardBatch:
    batch_id: str
    patch_ra: float
    expires_on: date


@dataclass(frozen=True)
class MeasureConfig:
    target_observation_angle_deg: float = 0.33
    distance_tolerance: float = 0.15
    max_tilt_deg: float = 20.0
    max_saturated_fraction: float = 0.01
    noise_floor: float = 0.01
    max_diffuse_ratio: float = 0.5
    max_marker_shift_px: float = 3.0
    min_sharpness: float = 0.25
    min_tape_px: int = 200
    seg_fraction: float = 0.3
    min_component_px: int = 50
    min_aspect: float = 2.5


@dataclass
class Capture:
    off: np.ndarray                      # raw codes, HxW
    on: np.ndarray
    markers_on: dict                     # id -> 4x2 corners (x, y)
    markers_off: dict
    focal_px: float
    captured_on: date
    batch: CardBatch | None
    tap: tuple | None = None             # (x, y) tap-to-confirm on a tape strip


@dataclass
class Measurement:
    failures: list = field(default_factory=list)   # codes, in gate order
    distance_mm: float | None = None
    target_distance_mm: float | None = None
    tilt_deg: float | None = None
    sharpness: float | None = None
    shift_px: float | None = None
    retro_signal: float | None = None
    diffuse_ratio: float | None = None
    tape_signal: float | None = None
    tape_px: int = 0
    ratio: float | None = None
    est_ra: float | None = None
    tape_mask: np.ndarray | None = field(default=None, repr=False)

    @property
    def ok(self):
        return not self.failures

    @property
    def message(self):
        return MESSAGES[self.failures[0]] if self.failures else None


# ---- primitives (each mirrored in Kotlin) ----------------------------------------------

def percentile(a, q):
    """Linear-interpolated percentile, same definition as numpy's default and the Kotlin twin."""
    return float(np.percentile(a, q))


def linearize(codes, p: DeviceProfile):
    n = np.clip((codes.astype(np.float64) - p.black_level) / (p.white_level - p.black_level), 0.0, 1.0)
    if p.raw_supported:
        return n
    xs, ys = zip(*p.gamma_curve)
    return np.interp(n, xs, ys)


def homography(src, dst):
    """4-point DLT, h33 = 1. src/dst: 4 (x, y) pairs."""
    a, b = [], []
    for (x, y), (u, v) in zip(src, dst):
        a.append([x, y, 1, 0, 0, 0, -u * x, -u * y]); b.append(u)
        a.append([0, 0, 0, x, y, 1, -v * x, -v * y]); b.append(v)
    h = np.linalg.solve(np.array(a, float), np.array(b, float))
    return np.append(h, 1.0).reshape(3, 3)


def project(h, pts):
    out = []
    for x, y in pts:
        w = h[2, 0] * x + h[2, 1] * y + h[2, 2]
        out.append(((h[0, 0] * x + h[0, 1] * y + h[0, 2]) / w, (h[1, 0] * x + h[1, 1] * y + h[1, 2]) / w))
    return out


def quad_mask(shape, quad):
    """Pixels whose centre (integer x, y) lies inside or on the convex quad."""
    hgt, wid = shape
    ys, xs = np.mgrid[0:hgt, 0:wid]
    pos = np.ones(shape, bool)
    neg = np.ones(shape, bool)
    for i in range(4):
        x1, y1 = quad[i]
        x2, y2 = quad[(i + 1) % 4]
        c = (x2 - x1) * (ys - y1) - (y2 - y1) * (xs - x1)
        pos &= c >= 0
        neg &= c <= 0
    return pos | neg


def components(binary):
    """4-connected labelling -> (labels, count). Label numbering differs from Kotlin; only masks are compared."""
    import scipy.ndimage as ndi
    labels, n = ndi.label(binary, structure=[[0, 1, 0], [1, 1, 1], [0, 1, 0]])
    return labels, n


def sharpness(lin, corners):
    """Strongest edges in the marker box (widened 20% so the border-to-card edge is in) relative
    to its contrast: ~1 for a crisp step, ~1/k for an edge smeared over k pixels."""
    hgt, wid = lin.shape
    xs = [c[0] for c in corners]; ys = [c[1] for c in corners]
    mx = 0.2 * (max(xs) - min(xs)); my = 0.2 * (max(ys) - min(ys))
    x0 = max(0, math.floor(min(xs) - mx)); x1 = min(wid - 1, math.ceil(max(xs) + mx))
    y0 = max(0, math.floor(min(ys) - my)); y1 = min(hgt - 1, math.ceil(max(ys) + my))
    r = lin[y0:y1 + 1, x0:x1 + 1]
    g = np.concatenate([np.abs(np.diff(r, axis=1)).ravel(), np.abs(np.diff(r, axis=0)).ravel()])
    return percentile(g, 99) / (percentile(r, 99) - percentile(r, 1) + 1e-9)


def target_distance_mm(p: DeviceProfile, cfg: MeasureConfig):
    """§6.3: distance at which flash->tape->lens subtends the target observation angle."""
    return p.flash_lens_offset_mm / math.tan(math.radians(cfg.target_observation_angle_deg))


# ---- pipeline ---------------------------------------------------------------------------

def measure(cap: Capture, p: DeviceProfile, cfg: MeasureConfig = MeasureConfig()) -> Measurement:
    m = Measurement()
    m.target_distance_mm = target_distance_mm(p, cfg)

    # Card gate: geometry needs all 4 markers in the torch-ON frame.
    if any(i not in cap.markers_on for i in card.MARKERS):
        m.failures.append("CARD_MISSING")
        return m
    if cap.batch is None:
        m.failures.append("CARD_UNKNOWN")
    elif cap.captured_on > cap.batch.expires_on:
        m.failures.append("CARD_EXPIRED")

    ids = sorted(card.MARKERS)
    centers = [tuple(np.asarray(cap.markers_on[i], float).mean(axis=0)) for i in ids]
    h = homography([card.marker_center(i) for i in ids], centers)

    # Pose gate. ponytail: distance from apparent marker size and one-axis tilt from the card's
    # aspect ratio; swap for solvePnP if two-axis tilt needs separating.
    sides = []
    for i in ids:
        c = np.asarray(cap.markers_on[i], float)
        sides += [float(np.hypot(*(c[(k + 1) % 4] - c[k]))) for k in range(4)]
    m.distance_mm = cap.focal_px * card.MARKER_MM / float(np.mean(sides))
    tl, tr, br, bl = centers
    w_img = (math.dist(tl, tr) + math.dist(bl, br)) / 2
    h_img = (math.dist(tl, bl) + math.dist(tr, br)) / 2
    expected = (card.marker_center(1)[0] - card.marker_center(0)[0]) / (card.marker_center(3)[1] - card.marker_center(0)[1])
    r = (w_img / h_img) / expected
    m.tilt_deg = math.degrees(math.acos(min(r, 1 / r)))
    t = m.target_distance_mm
    if m.distance_mm > t * (1 + cfg.distance_tolerance):
        m.failures.append("TOO_FAR")
    elif m.distance_mm < t * (1 - cfg.distance_tolerance):
        m.failures.append("TOO_CLOSE")
    if m.tilt_deg > cfg.max_tilt_deg:
        m.failures.append("TILT")

    lin_off, lin_on = linearize(cap.off, p), linearize(cap.on, p)

    # Blur gate: edge sharpness on markers + frame alignment (OFF markers may be absent at night).
    m.sharpness = min(sharpness(lin_on, cap.markers_on[i]) for i in ids)
    shifts = [float(np.max(np.hypot(*(np.asarray(cap.markers_on[i], float) - np.asarray(cap.markers_off[i], float)).T)))
              for i in ids if i in cap.markers_off]
    m.shift_px = max(shifts) if shifts else 0.0
    if m.sharpness < cfg.min_sharpness or m.shift_px > cfg.max_marker_shift_px:
        m.failures.append("BLUR")

    diff = np.maximum(lin_on - lin_off, 0.0)
    shape = diff.shape
    retro = quad_mask(shape, project(h, card.rect_corners(card.inset(card.RETRO_PATCH))))
    diffuse = quad_mask(shape, project(h, card.rect_corners(card.inset(card.DIFFUSE_PATCH))))
    outside = ~quad_mask(shape, project(h, card.outline(card.CARD_MARGIN_MM)))

    # Tape segmentation v1: brightest region of the difference image, long strips only.
    vals = diff[outside]
    thr = max(cfg.seg_fraction * percentile(vals, 99.5), cfg.noise_floor) if vals.size else math.inf
    labels, n = components((diff > thr) & outside)
    tape = np.zeros(shape, bool)
    if cap.tap is not None:
        lab = labels[cap.tap[1], cap.tap[0]]
        if lab and np.count_nonzero(labels == lab) >= cfg.min_component_px:
            tape = labels == lab
    else:
        # ponytail: bbox aspect misses diagonal strips; tap-to-confirm covers those.
        for lab in range(1, n + 1):
            ys, xs = np.nonzero(labels == lab)
            if ys.size < cfg.min_component_px:
                continue
            bw, bh = xs.max() - xs.min() + 1, ys.max() - ys.min() + 1
            if max(bw, bh) / min(bw, bh) >= cfg.min_aspect:
                tape[ys, xs] = True
    m.tape_px = int(tape.sum())
    m.tape_mask = tape

    # Saturation gate on raw ON codes.
    sat = cap.on >= p.white_level
    if any(mask.any() and sat[mask].mean() > cfg.max_saturated_fraction for mask in (tape, retro)):
        m.failures.append("SATURATED")

    # Signal gate: torch return off the retro patch must clear the noise floor and clearly
    # beat the diffuse patch, or we're not seeing retroreflection at all.
    m.retro_signal = percentile(diff[retro], 50) if retro.any() else 0.0
    diffuse_signal = percentile(diff[diffuse], 50) if diffuse.any() else 0.0
    m.diffuse_ratio = diffuse_signal / m.retro_signal if m.retro_signal > 0 else math.inf
    if m.retro_signal < cfg.noise_floor:
        m.failures.append("LOW_SIGNAL")
    elif m.diffuse_ratio > cfg.max_diffuse_ratio:
        m.failures.append("NO_RETRO")

    if m.tape_px < cfg.min_tape_px:
        m.failures.append("COVERAGE")

    if m.tape_px and m.retro_signal > 0:
        m.tape_signal = percentile(diff[tape], 50)
        m.ratio = m.tape_signal / m.retro_signal
        if cap.batch is not None:
            m.est_ra = m.ratio * cap.batch.patch_ra * p.geometry_correction
    return m

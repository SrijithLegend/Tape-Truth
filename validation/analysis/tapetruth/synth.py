"""Synthetic torch-OFF/ON frame pairs with known truth, for tests and golden vectors.

Simple model: OFF = ambient * albedo; ON = OFF + torch * retro_coefficient. Encoded with
gamma 2.2 to 8-bit, like a YUV luma plane.
"""
from __future__ import annotations

import numpy as np

from . import card
from .measure import homography, project, quad_mask

GAMMA = 2.2
GAMMA_CURVE = [[i / 16, (i / 16) ** GAMMA] for i in range(17)]

_PATTERNS = {}


def _marker_bits(mid):
    if mid not in _PATTERNS:
        import cv2
        d = cv2.aruco.getPredefinedDictionary(cv2.aruco.DICT_4X4_50)
        _PATTERNS[mid] = cv2.aruco.generateImageMarker(d, mid, 6) > 0
    return _PATTERNS[mid]


def render(shape=(180, 240), card_quad=((40, 20), (150, 25), (148, 95), (38, 90)),
           tape_rect=(20, 120, 220, 140), tape_r=0.4, retro_r=1.0, ambient=0.3, torch=0.5,
           shift=(0, 0), noise=0.0, seed=0):
    """Returns (off_codes, on_codes, markers_on, markers_off). Image coords are pixel centres."""
    hgt, wid = shape
    h = homography(card.outline(), card_quad)
    hinv = np.linalg.inv(h)
    ys, xs = np.mgrid[0:hgt, 0:wid].astype(float)
    w = hinv[2, 0] * xs + hinv[2, 1] * ys + hinv[2, 2]
    cx = (hinv[0, 0] * xs + hinv[0, 1] * ys + hinv[0, 2]) / w
    cy = (hinv[1, 0] * xs + hinv[1, 1] * ys + hinv[1, 2]) / w

    albedo = np.full(shape, 0.25)          # background
    retro = np.full(shape, 0.002)
    on_card = quad_mask(shape, card_quad)
    albedo[on_card] = 0.85; retro[on_card] = 0.02     # white diffuse card stock

    def in_rect(r):
        return on_card & (cx >= r[0]) & (cx < r[2]) & (cy >= r[1]) & (cy < r[3])

    for r, a, k in ((card.RETRO_PATCH, 0.6, retro_r), (card.DIFFUSE_PATCH, 0.9, 0.04)):
        sel = in_rect(r); albedo[sel] = a; retro[sel] = k
    for mid, (mx, my) in card.MARKERS.items():
        sel = in_rect((mx, my, mx + card.MARKER_MM, my + card.MARKER_MM))
        bits = _marker_bits(mid)
        gx = np.clip(((cx - mx) / card.MARKER_MM * 6).astype(int), 0, 5)
        gy = np.clip(((cy - my) / card.MARKER_MM * 6).astype(int), 0, 5)
        white = bits[gy, gx]
        albedo[sel & white] = 0.85; albedo[sel & ~white] = 0.04
        retro[sel & white] = 0.02; retro[sel & ~white] = 0.001

    x0, y0, x1, y1 = tape_rect
    tape = (xs >= x0) & (xs < x1) & (ys >= y0) & (ys < y1)
    albedo[tape] = 0.6; retro[tape] = tape_r

    rng = np.random.default_rng(seed)
    lin_off = ambient * albedo
    lin_on = np.roll(lin_off, shift, axis=(0, 1)) + torch * np.roll(retro, shift, axis=(0, 1))

    def enc(lin):
        lin = lin + (rng.normal(0, noise, lin.shape) if noise else 0)
        return np.round(255 * np.clip(lin, 0, 1) ** (1 / GAMMA)).astype(np.uint8)

    corners = {mid: np.array(project(h, card.rect_corners((mx, my, mx + card.MARKER_MM, my + card.MARKER_MM))))
               for mid, (mx, my) in card.MARKERS.items()}
    dy, dx = shift
    corners_on = {k: v + [dx, dy] for k, v in corners.items()}
    return enc(lin_off), enc(lin_on), corners_on, corners

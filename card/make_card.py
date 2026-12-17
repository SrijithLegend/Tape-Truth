"""Render the reference card print layout for one batch (spec §4).

    python card/make_card.py BATCH_ID [--px-per-mm 20] [--out card-BATCH_ID.png]

Geometry comes from validation/analysis/tapetruth/card.py, the same constants the
measurement code uses. The retro patch area prints as a hatched placeholder: the real
retro-reflective sheeting is laminated there and calibrated with a retroreflectometer, and
that R_A is entered against the batch ID in the config service.
"""
import argparse
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "validation" / "analysis"))
from tapetruth import card  # noqa: E402


def render(batch_id, s=20):
    W, H = int(card.WIDTH_MM * s), int(card.HEIGHT_MM * s)
    img = np.full((H, W), 255, np.uint8)
    px = lambda v: int(round(v * s))
    d = cv2.aruco.getPredefinedDictionary(getattr(cv2.aruco, card.ARUCO_DICT))
    for mid, (x, y) in card.MARKERS.items():
        m = cv2.aruco.generateImageMarker(d, mid, px(card.MARKER_MM))
        img[px(y):px(y) + m.shape[0], px(x):px(x) + m.shape[1]] = m

    x0, y0, x1, y1 = map(px, card.RETRO_PATCH)
    for k in range(x0 - (y1 - y0), x1, px(4)):          # hatching = "laminate retro sheeting here"
        cv2.line(img, (k, y1), (k + (y1 - y0), y0), 170, 2)
    mask = np.zeros_like(img); cv2.rectangle(mask, (x0, y0), (x1, y1), 255, -1)
    img[(mask == 0) & (img == 170)] = 255
    cv2.rectangle(img, (x0, y0), (x1, y1), 0, 2)
    dx0, dy0, dx1, dy1 = map(px, card.DIFFUSE_PATCH)
    cv2.rectangle(img, (dx0, dy0), (dx1, dy1), 0, 2)     # diffuse patch: plain matte white stock

    qr = cv2.QRCodeEncoder.create().encode(batch_id)
    qx0, qy0, qx1, qy1 = map(px, card.QR_BOX)
    img[qy0:qy1, qx0:qx1] = cv2.resize(qr, (qx1 - qx0, qy1 - qy0), interpolation=cv2.INTER_NEAREST)

    font, fs = cv2.FONT_HERSHEY_SIMPLEX, s / 20 * 0.9
    cv2.putText(img, "RETRO", (x0 + px(3), y1 - px(3)), font, fs, 0, 2)
    cv2.putText(img, "DIFFUSE WHITE", (dx0 + px(3), dy1 - px(3)), font, fs, 0, 2)
    cv2.putText(img, batch_id, (px(45), px(128)), font, fs, 0, 2)
    cv2.rectangle(img, (0, 0), (W - 1, H - 1), 0, 1)
    return img


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("batch_id")
    ap.add_argument("--px-per-mm", type=int, default=20)
    ap.add_argument("--out")
    a = ap.parse_args()
    out = a.out or f"card-{a.batch_id}.png"
    img = render(a.batch_id, a.px_per_mm)
    if out.lower().endswith(".pdf"):
        # A4 page with the card at true size and a 100 mm check line; print at "Actual size".
        from PIL import Image   # pip install pillow; only needed for PDF output
        s = a.px_per_mm
        page = np.full((297 * s, 210 * s), 255, np.uint8)
        x0, y0 = 5 * s, 20 * s
        page[y0:y0 + img.shape[0], x0:x0 + img.shape[1]] = img
        ry = y0 + img.shape[0] + 25 * s
        cv2.line(page, (x0, ry), (x0 + 100 * s, ry), 0, 3)
        for t in range(0, 101, 10):
            cv2.line(page, (x0 + t * s, ry - (4 if t % 50 else 7) * s), (x0 + t * s, ry), 0, 3)
        cv2.putText(page, "This line must measure exactly 100 mm. If not, reprint at Actual size / 100%.",
                    (x0, ry + 9 * s), cv2.FONT_HERSHEY_SIMPLEX, s / 20 * 0.9, 0, 2)
        Image.fromarray(page).save(out, resolution=s * 25.4)
        print(f"{out}: A4, print at Actual size / 100% (no fit-to-page), then check the 100 mm line")
    else:
        cv2.imwrite(out, img)
        print(f"{out}: print at {a.px_per_mm * 25.4:.0f} dpi for true size ({card.WIDTH_MM:.0f} x {card.HEIGHT_MM:.0f} mm)")

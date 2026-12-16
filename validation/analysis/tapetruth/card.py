"""Reference card geometry, in card millimetres (origin top-left, x right, y down).

Mirrors android/core/measure/.../Card.kt. Change both together; the golden test catches drift.
"""

WIDTH_MM = 200.0
HEIGHT_MM = 130.0
MARKER_MM = 30.0
ARUCO_DICT = "DICT_4X4_50"

# id -> top-left corner of the marker square. Order of ids: TL, TR, BR, BL.
MARKERS = {0: (10.0, 10.0), 1: (160.0, 10.0), 2: (160.0, 90.0), 3: (10.0, 90.0)}

# (x0, y0, x1, y1)
RETRO_PATCH = (25.0, 48.0, 95.0, 82.0)
DIFFUSE_PATCH = (105.0, 48.0, 175.0, 82.0)
QR_BOX = (82.0, 88.0, 118.0, 124.0)

PATCH_INSET = 0.1      # sample only the inner 80% of each patch, away from edges
CARD_MARGIN_MM = 5.0   # exclusion zone around the card when looking for tape


def marker_center(mid):
    x, y = MARKERS[mid]
    return (x + MARKER_MM / 2, y + MARKER_MM / 2)


def inset(rect, f=PATCH_INSET):
    x0, y0, x1, y1 = rect
    dx, dy = (x1 - x0) * f, (y1 - y0) * f
    return (x0 + dx, y0 + dy, x1 - dx, y1 - dy)


def rect_corners(rect):
    x0, y0, x1, y1 = rect
    return [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]


def outline(margin=0.0):
    return rect_corners((-margin, -margin, WIDTH_MM + margin, HEIGHT_MM + margin))

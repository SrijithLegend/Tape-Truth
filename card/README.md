# Reference card

200 × 130 mm. Geometry is defined once in `validation/analysis/tapetruth/card.py` (mirrored in Kotlin `Card.kt`).

| Element | Position (mm) | Notes |
|---|---|---|
| ArUco `DICT_4X4_50` id 0 / 1 / 2 / 3 | TL (10,10) · TR (160,10) · BR (160,90) · BL (10,90), 30 mm square | Pose + patch location |
| Retro patch | (25,48)–(95,82) | Laminate retro-reflective sheeting; calibrate R_A with a meter |
| Diffuse white patch | (105,48)–(175,82) | Matte white; ambient/exposure sanity check |
| Batch QR | (82,88)–(118,124) | Encodes batch ID → `GET /cards/{batch_id}` |

```
python card/make_card.py DEV-0001 --out card/card-DEV-0001.pdf   # A4 PDF: print at Actual size, check the 100 mm line
python card/make_card.py DEV-0001                                # card-DEV-0001.png, print at 508 dpi
```

Cards wear out: each batch has an `expires_on`, and expired batches return "Card expired".

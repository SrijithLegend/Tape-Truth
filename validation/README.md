# Phase 0 — validation

Proves the physics before any app polish (spec §12). Exit: on ~10 tape samples × 3 phones vs a real retroreflectometer, pass/fail agrees every time, ranking matches, and Pearson r > 0.8 per phone.

- `analysis/tapetruth/` — measurement core (Python twin of Android `:core:measure` / `:core:verdict`).
- `analysis/analyze.py DATASET` — runs ArUco detection + measurement on lab captures, writes `results.csv`, prints the exit-criterion verdict.
- `analysis/make_golden.py` — regenerates `datasets/golden/cases.json`, which the Kotlin tests replay so phone and lab compute the same numbers.
- `capture-app/` — minimal Android tool that writes the dataset format `analyze.py` reads.

```
cd validation/analysis
pip install numpy scipy opencv-contrib-python pytest
python -m pytest -q
```

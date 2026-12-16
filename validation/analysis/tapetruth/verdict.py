"""Verdict engine (spec §7). Python twin of android :core:verdict."""
from __future__ import annotations

from dataclasses import dataclass

# RETAKE outranks MARGINAL (an unmeasured side can't be called acceptable) but not FAIL
# (a side that definitely failed is a fail whatever the others say).
SEVERITY = {"PASS": 0, "MARGINAL": 1, "RETAKE": 2, "FAIL": 3}


@dataclass(frozen=True)
class ThresholdSet:
    version: str
    rules: dict   # colour -> {"min_ra": float, "marginal_band": float}


def evaluate(failures, est_ra, colour, ts: ThresholdSet):
    """-> (verdict, reason). reason is the first failure code for RETAKE, else None."""
    if failures:
        return "RETAKE", failures[0]
    rule = ts.rules.get(colour)
    if rule is None or est_ra is None:
        return "RETAKE", "NO_RULE"
    lo, band = rule["min_ra"], rule["marginal_band"]
    if est_ra >= lo + band:
        return "PASS", None
    if est_ra >= lo - band:
        return "MARGINAL", None
    return "FAIL", None


def overall(verdicts):
    return max(verdicts, key=SEVERITY.__getitem__)

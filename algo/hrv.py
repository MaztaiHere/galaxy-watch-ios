"""Heartbeat-interval (IBI) cleaning and HRV metrics for wrist data.

Method notes (be honest about what this is):
- Metric definitions (RMSSD, SDNN, pNN50) follow the Task Force 1996 standard and Shaffer & Ginsberg 2017.
- Artifact handling here is a transparent HEURISTIC (physiological range + local-median deviation), not a
  beat-classification algorithm. The Task Force warns simple filters can misbehave, so every result reports
  how many beats were rejected, and windows with too many rejected beats are discarded rather than "repaired".
- No interpolation: RMSSD uses only pairs of consecutive, accepted beats.
"""
from __future__ import annotations
import math
import statistics
from dataclasses import dataclass

MIN_IBI_MS = 300      # 200 bpm
MAX_IBI_MS = 2000     # 30 bpm
MEDIAN_WINDOW = 11    # beats centred on the one being judged
MAX_DEVIATION = 0.25  # fraction of the local median


@dataclass
class Cleaned:
    ibi: list[float]
    accepted: list[bool]

    @property
    def rejected_fraction(self) -> float:
        return 0.0 if not self.ibi else 1 - sum(self.accepted) / len(self.ibi)


def clean_ibi(ibi_ms: list[float]) -> Cleaned:
    n = len(ibi_ms)
    ok = [MIN_IBI_MS <= x <= MAX_IBI_MS for x in ibi_ms]
    half = MEDIAN_WINDOW // 2
    for i in range(n):
        if not ok[i]:
            continue
        lo, hi = max(0, i - half), min(n, i + half + 1)
        neighbours = [ibi_ms[j] for j in range(lo, hi) if j != i and MIN_IBI_MS <= ibi_ms[j] <= MAX_IBI_MS]
        if len(neighbours) >= 4:
            med = statistics.median(neighbours)
            if abs(ibi_ms[i] - med) > MAX_DEVIATION * med:
                ok[i] = False
    return Cleaned(list(ibi_ms), ok)


def successive_differences(c: Cleaned) -> list[float]:
    return [c.ibi[i + 1] - c.ibi[i] for i in range(len(c.ibi) - 1) if c.accepted[i] and c.accepted[i + 1]]


def rmssd(c: Cleaned) -> float | None:
    d = successive_differences(c)
    return math.sqrt(sum(x * x for x in d) / len(d)) if len(d) >= 2 else None


def sdnn(c: Cleaned) -> float | None:
    good = [x for x, a in zip(c.ibi, c.accepted) if a]
    return statistics.stdev(good) if len(good) >= 3 else None


def pnn50(c: Cleaned) -> float | None:
    d = successive_differences(c)
    return 100.0 * sum(abs(x) > 50 for x in d) / len(d) if d else None


def window_metrics(ibi_ms: list[float], window_beats: int = 300, min_valid: float = 0.80) -> list[dict]:
    """Non-overlapping windows (~5 min at 60 bpm). A window is reported only if enough beats are accepted."""
    out = []
    for start in range(0, len(ibi_ms) - window_beats + 1, window_beats):
        c = clean_ibi(ibi_ms[start:start + window_beats])
        usable = 1 - c.rejected_fraction >= min_valid
        out.append({
            "start_beat": start, "rejected": round(c.rejected_fraction, 3), "usable": usable,
            "rmssd": rmssd(c) if usable else None, "sdnn": sdnn(c) if usable else None,
            "pnn50": pnn50(c) if usable else None,
            "ln_rmssd": math.log(rmssd(c)) if usable and (rmssd(c) or 0) > 0 else None,
        })
    return out


# ------------------------------------------------------------------ self-test on synthetic data
def _synthetic(n: int, seed: int = 1, artifact_rate: float = 0.0):
    import random
    rnd = random.Random(seed)
    t, ibi, clean = 0.0, [], []
    for _ in range(n):
        v = 900 + 45 * math.sin(2 * math.pi * t / 4.0) + rnd.gauss(0, 12)
        t += v / 1000
        clean.append(v)
        if rnd.random() < artifact_rate:
            v = rnd.choice([v * 0.5, v * 1.8, v + 400, v - 380])   # missed/extra beats and spikes
        ibi.append(v)
    return ibi, clean


if __name__ == "__main__":
    ibi, truth = _synthetic(1500, artifact_rate=0.04)
    truth_c = Cleaned(truth, [True] * len(truth))
    naive_c = Cleaned(ibi, [True] * len(ibi))
    cleaned = clean_ibi(ibi)
    t, nv, cl = rmssd(truth_c), rmssd(naive_c), rmssd(cleaned)
    print(f"true RMSSD {t:.1f} ms | naive (no cleaning) {nv:.1f} ms | cleaned {cl:.1f} ms | rejected {cleaned.rejected_fraction:.1%}")
    assert nv > 1.5 * t, "synthetic artifacts should inflate the naive value"
    assert abs(cl - t) / t < 0.20, "cleaned RMSSD should land within 20% of the truth"
    clean_only = clean_ibi(truth)
    assert clean_only.rejected_fraction < 0.03, "clean data should be almost fully accepted"
    print(f"clean data: rejected {clean_only.rejected_fraction:.1%} (false rejections)")
    w = window_metrics(ibi)
    print(f"{len(w)} windows, usable {sum(x['usable'] for x in w)}; first: {w[0]}")
    print("OK")

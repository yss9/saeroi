from pathlib import Path
import csv
import math
import statistics
from collections import Counter

ROOT = Path(__file__).resolve().parent


def rows(name):
    with (ROOT / name).open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def latency(samples):
    ms = sorted(float(row["latency_ms"]) for row in samples)
    return f"n={len(ms)} p50={statistics.median(ms):.2f} ms p95={ms[math.ceil(.95 * len(ms)) - 1]:.2f} ms"


trades = rows("trade.csv")
for clients in ("1", "8", "32"):
    for shape in ("hot", "split"):
        samples = [r for r in trades if r["shape"] == shape and r["clients"] == clients
                   and int(r["round"]) > 0]
        assert Counter(r["result"] for r in samples) == {"OK": 144, "QUANTITY": 144}
        print("trade", clients, shape, latency(samples))

approvals = rows("approval.csv")
for phase in ("before", "after"):
    samples = [r for r in approvals if r["phase"] == phase and int(r["round"]) >= 4]
    counts = Counter(r["status"] for r in samples)
    assert len(samples) == 40 and counts["APPROVED"] == (40 if phase == "before" else 20)
    print("approval", phase, latency(samples), dict(counts))

journeys = rows("journey.csv")
for variant in ("single", "linked"):
    subset = [r for r in journeys if r["baseline_or_variant"] == variant]
    times = [float(r["value"]) for r in subset if r["metric_name"] == "journey_elapsed"]
    median = statistics.median(times)
    assert len(times) == 5 and median == float(next(r["value"] for r in subset if r["metric_name"] == "all_p50"))
    print("journey", variant, "median", median, "ms")

for r in rows("agent.csv"):
    assert int(r["external_model_calls"]) == 0
    print("policy", r["variant"], "completed", r["completion_per40"], "/ 40")

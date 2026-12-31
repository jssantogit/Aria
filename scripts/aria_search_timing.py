"""Summarize adapter calls. Nested intervals overlap, so never sum their durations as latency."""
import csv
import math
import statistics
from collections import Counter, defaultdict
from pathlib import Path


def union(spans, cutoff):
    total = end = 0
    for start, stop in sorted(spans):
        stop = min(stop, cutoff)
        total += max(0, stop - max(start, end))
        end = max(end, stop)
    return total


def stats(values):
    ordered = sorted(values)
    if not ordered:
        return "n=0"
    return f"n={len(values)} p50={statistics.median(ordered)/1000:.3f}ms p95={ordered[math.ceil(.95*len(ordered))-1]/1000:.3f}ms"


def read(path):
    with path.open(encoding="utf8") as f:
        return list(csv.DictReader(f, delimiter="\t"))


def report(folder):
    cases = read(folder/"journey.tsv")
    events = read(folder/"search-timing.tsv")
    groups = defaultdict(list)
    by_case = defaultdict(list)
    for e in events:
        e["span"] = int(e["start_us"]), int(e["end_us"])
        assert 0 <= e["span"][0] <= e["span"][1]
        by_case[int(e["case"])].append(e)
        groups[e["stage"], e["source"], e["operation"]].append(e)
    print("Adapter calls and nested stages, repeated keys include retries")
    for key, rows in sorted(groups.items()):
        print(*key, stats([b-a for a,b in (e["span"] for e in rows)]),
              "repeated", sum(int(e["repeat"]) for e in rows), dict(Counter(e["outcome"] for e in rows)))
    totals = defaultdict(list)
    for i, case in enumerate(cases):
        rows = by_case[i]
        calls = [e for e in rows if e["stage"] in {"search","lookup","detail"}]
        assert calls and any(e["stage"] == "index" for e in rows), i
        for field in ("first_ms", "settled_ms"):
            cutoff = int(case[field])*1000
            if cutoff < 0:
                continue
            active = union([e["span"] for e in calls], cutoff)
            verify = [e["span"] for e in rows if e["stage"] == "verify"]
            totals[field,"provider_active"].append(active)
            totals[field,"outside_provider_calls"].append(cutoff-active)
            totals[field,"verification_including_calls"].append(union(verify, cutoff))
            for source in ("AMS","SPOTIFY","YOUTUBE_MUSIC"):
                spans = [e["span"] for e in calls if e["source"] == source]
                if spans:
                    totals[field,source].append(union(spans, cutoff))
        first = int(case["first_ms"])
        if first >= 0:
            totals["settled_ms","after_first"].append((int(case["settled_ms"])-first)*1000)
    print("Per-query wall time, overlapping intervals counted once within each metric")
    for key, times in sorted(totals.items()):
        print(*key, stats(times))


if __name__ == "__main__":
    assert union([(0,10),(2,4),(8,20),(24,30)],26) == 22
    assert union([(5,20),(50,80)],10) == 5
    report(Path("journey"))

"""One validated input contract for collecting and replaying localized searches."""
import hashlib
import json
from pathlib import Path
import sys


def chart_index(chart):
    index = {}
    for row in chart:
        key = row["market"], row["id"]
        if not all(isinstance(s, str) and s.strip() for s in key) or key in index:
            raise ValueError("Invalid or duplicate market and track ID")
        index[key] = row
    if not index:
        raise ValueError("Empty chart")
    return index


def queue(chart, report):
    index = chart_index(chart)
    seen = set()
    pending = []
    for row in report["rows"]:
        key = row["market"], row["providers"]["ams"]
        if key in seen or key not in index:
            raise ValueError("Duplicate or unknown position")
        seen.add(key)
        if row["status"] == "unconfirmed":
            pending.append(index[key])
    return pending


def validate(pending, searches):
    from aria_chart_enrichment import SOURCES
    expected = {(r["market"], r["id"], p) for r in pending for p in SOURCES}
    actual = [(s["market"], s["ams"], s["provider"]) for s in searches]
    if len(actual) != len(expected) or set(actual) != expected:
        raise ValueError("Missing, duplicate or unexpected provider response")


if __name__ == "__main__":
    root = Path(sys.argv[1])
    raw = (root/"charts.json").read_bytes()
    report = json.loads((root/"previous.json").read_bytes())
    if report["chart_digest"] != hashlib.sha256(raw).hexdigest():
        raise ValueError("Report belongs to a different chart")
    pending = queue(json.loads(raw), report)
    (root/"pending.json").write_text(json.dumps(pending))
    print("LOCALE_INPUT", len(pending))

"""Summarize a candidate-only plan; export review tasks, never approve audio."""
import argparse
import hashlib
import json
import re
from collections import Counter
from pathlib import Path

PHASES = ("CALIBRATION", "VALIDATION", "HOLDOUT")
MAX_BYTES = 4 * 1024 * 1024


def canonical_digest(row):
    return hashlib.sha256(json.dumps(row, ensure_ascii=False, sort_keys=True,
                                    separators=(",", ":")).encode("utf-8")).hexdigest()


def summarize(plan):
    if plan["status"] != "CANDIDATES_ONLY" or plan["review_required"] is not True:
        raise ValueError("not a candidate-only plan")
    if not re.fullmatch(r"[0-9a-f]{64}", plan["metadata_sha256"]):
        raise ValueError("missing metadata digest")
    candidates = plan["candidates"]
    if len(candidates) > 2000:
        raise ValueError("too many candidates")
    ids, source_hashes, artist_phases = set(), set(), {}
    for row in candidates:
        phase = row["split"]
        if (phase not in PHASES or row["rights_review"] != "REQUIRED"
                or not row["recording_id"] or not row["artist_group"]
                or not re.fullmatch(r"[0-9a-f]{40}", row["source_sha1"])):
            raise ValueError("invalid candidate")
        if row["recording_id"] in ids or row["source_sha1"] in source_hashes:
            raise ValueError("duplicate candidate")
        ids.add(row["recording_id"])
        source_hashes.add(row["source_sha1"])
        if artist_phases.setdefault(row["artist_group"], phase) != phase:
            raise ValueError("cross-phase artist")
    counts = Counter(row["split"] for row in candidates)
    if dict(counts) != plan["counts"]:
        raise ValueError("inconsistent plan totals")
    readiness, review = {}, []
    for phase in PHASES:
        rows = [r for r in candidates if r["split"] == phase]
        if phase == "HOLDOUT":
            # No identities, genre/artist breakdown or review tasks for holdout.
            readiness[phase] = {"candidates": len(rows), "sealed": True}
            continue
        readiness[phase] = {"candidates": len(rows),
                            "artist_groups": len({r["artist_group"] for r in rows}),
                            "genres": dict(sorted(Counter(r["genre"] for r in rows).items()))}
        for row in sorted(rows, key=lambda r: r["recording_id"]):
            review.append({"candidate_digest": canonical_digest(row), "candidate": row,
                           "review_decision": "PENDING",
                           "source_evidence": None, "license_evidence": None,
                           "identity_evidence": None})
    # Minimum 12 is a model-fit contract, not a power calculation. Validation
    # thresholds are provisional planning floors, not a production quality gate.
    reasons = []
    if readiness["CALIBRATION"]["candidates"] < 12:
        reasons.append("fewer_than_12_calibration_candidates")
    if readiness["VALIDATION"]["candidates"] < 12:
        reasons.append("fewer_than_12_validation_candidates")
    if readiness["VALIDATION"]["artist_groups"] < 4:
        reasons.append("fewer_than_4_validation_artist_groups")
    return {"status": "INSUFFICIENT_CANDIDATES" if reasons else "REVIEW_PENDING",
            "reasons": reasons, "metadata_sha256": plan["metadata_sha256"],
            "dataset": plan["dataset"], "phases": readiness, "review_required": True,
            "audio_authorized": False, "review_tasks": review}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("plan", type=Path)
    parser.add_argument("review", type=Path)
    args = parser.parse_args()
    with args.plan.open("rb") as stream:
        raw = stream.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("plan too large")
    result = summarize(json.loads(raw))
    with args.review.open("x", encoding="utf-8") as stream:
        json.dump(result, stream, ensure_ascii=False, sort_keys=True, indent=2)
        stream.write("\n")
    public = {k: result[k] for k in ("status", "reasons", "phases", "audio_authorized")}
    print("ARIA_CORPUS_READINESS " + json.dumps(public, sort_keys=True))


if __name__ == "__main__":
    main()

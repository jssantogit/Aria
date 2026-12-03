#!/usr/bin/env python3
"""Verify the dedicated JVM proof ran (not skipped); print aggregate only."""
import argparse
from pathlib import Path
import re
import xml.etree.ElementTree as ET

LIVE_PATTERN = re.compile(
    r"MB_REAL_INDEX_LIVE genres=(\d+) attempts=(\d+) accepted=(\d+) "
    r"unavailable=(\d+) rejected=(\d+) changed_votes=(\d+) identity_mismatch=(\d+)"
)

def validate(expected_path, result_path, required, require_live=False):
    values = dict(line.split("=", 1) for line in expected_path.read_text(encoding="ascii").splitlines())
    count = int(values["entries"])
    rows = sum(int(values[f"entry.{i}.rows"]) for i in range(count))
    if count != required:
        raise ValueError("unexpected proof scope")
    root = ET.parse(result_path).getroot()
    cases = root.findall("testcase")
    expected_cases = {
        "everySignedBundleEntryMatchesProducerAggregate",
        "corruptBundleDoesNotAdvanceTheDurableFloor",
    }
    if (len(cases) != 2 or {case.get("name") for case in cases} != expected_cases
            or any(case.find(tag) is not None for case in cases for tag in ("skipped", "failure", "error"))
            or any(int(root.get(name, "0")) != 0 for name in ("skipped", "failures", "errors"))):
        raise ValueError("JVM roundtrip proof missing, skipped or failed")

    output_lines = [
        line.strip()
        for output in root.iter("system-out")
        for line in (output.text or "").splitlines()
    ]
    reader = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_READER ")]
    if reader != [f"MB_ROUNDTRIP_READER entries={count} rows={rows}"]:
        raise ValueError("JVM roundtrip aggregate missing or inconsistent")
    guards = [line for line in output_lines if line.startswith("MB_BUNDLE_CORRUPTION_GUARD ")]
    if guards != ["MB_BUNDLE_CORRUPTION_GUARD rejected_index=1 floor_unchanged=true"]:
        raise ValueError("atomic bundle corruption guard missing or inconsistent")

    live = [line for line in output_lines if line.startswith("MB_REAL_INDEX_LIVE ")]
    if require_live:
        if len(live) != 1:
            raise ValueError("live MusicBrainz proof missing or duplicated")
        match = LIVE_PATTERN.fullmatch(live[0])
        if match is None:
            raise ValueError("live MusicBrainz proof has invalid aggregate format")
        genres, attempts, accepted, unavailable, rejected, changed_votes, identity_mismatch = map(
            int, match.groups()
        )
        if (genres != count or not count <= attempts <= count * 24
                or accepted != count or accepted + unavailable + rejected != attempts
                or changed_votes > accepted or identity_mismatch > rejected):
            raise ValueError("live exact lookup aggregate incomplete or inconsistent")
        live_result = {
            "genres": genres,
            "attempts": attempts,
            "accepted": accepted,
            "unavailable": unavailable,
            "rejected": rejected,
            "changed_votes": changed_votes,
            "identity_mismatch": identity_mismatch,
        }
    else:
        if live:
            raise ValueError("unexpected live proof in synthetic-only validation")
        live_result = None
    return count, rows, live_result

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("expected", type=Path)
    parser.add_argument("result", type=Path)
    parser.add_argument("--count", type=int, required=True)
    parser.add_argument("--require-live", action="store_true")
    args = parser.parse_args()
    count, rows, live = validate(args.expected, args.result, args.count, args.require_live)
    print(f"MB_ROUNDTRIP_VERIFIED entries={count} rows={rows}")
    if live is not None:
        print(
            "MB_REAL_INDEX_LIVE_VERIFIED "
            f"genres={live['genres']} attempts={live['attempts']} accepted={live['accepted']} "
            f"unavailable={live['unavailable']} rejected={live['rejected']} "
            f"changed_votes={live['changed_votes']} identity_mismatch={live['identity_mismatch']}"
        )

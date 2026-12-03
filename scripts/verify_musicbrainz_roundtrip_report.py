#!/usr/bin/env python3
"""Verify the dedicated JVM proof ran (not skipped); print aggregate only."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET

def validate(expected_path, result_path, required):
    values = dict(line.split("=",1) for line in expected_path.read_text(encoding="ascii").splitlines())
    count = int(values["entries"])
    rows = sum(int(values[f"entry.{i}.rows"]) for i in range(count))
    if count != required:
        raise ValueError("unexpected proof scope")
    root = ET.parse(result_path).getroot()
    cases = root.findall("testcase")
    if (len(cases) != 1 or cases[0].get("name") != "everySignedBundleEntryMatchesProducerAggregate"
            or any(cases[0].find(tag) is not None for tag in ("skipped","failure","error"))
            or any(int(root.get(name,"0")) != 0 for name in ("skipped","failures","errors"))):
        raise ValueError("JVM roundtrip proof missing, skipped or failed")
    actual = [line.strip() for output in root.iter("system-out")
              for line in (output.text or "").splitlines()
              if line.startswith("MB_ROUNDTRIP_READER ")]
    if actual != [f"MB_ROUNDTRIP_READER entries={count} rows={rows}"]:
        raise ValueError("JVM roundtrip aggregate missing or inconsistent")
    return count, rows

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("expected",type=Path)
    p.add_argument("result",type=Path)
    p.add_argument("--count",type=int,required=True)
    a=p.parse_args()
    count,rows=validate(a.expected,a.result,a.count)
    print(f"MB_ROUNDTRIP_VERIFIED entries={count} rows={rows}")

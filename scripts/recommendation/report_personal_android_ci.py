"""Validate aggregate-only recommendation evidence from Gradle JUnit XML."""
import argparse
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

from report_personal_sparse_library import aggregate as aggregate_v1, PREFIX as V1
from report_personal_sparse_noise import PREFIX as NOISE
from report_personal_sparse_depth import PREFIX as DEPTH
from report_personal_sparse_exposure import aggregate as aggregate_v2, PREFIX as EXPOSURE
from report_personal_polarity import aggregate as aggregate_polarity, PREFIX as POLARITY
from report_personal_opportunity import aggregate as aggregate_opportunity, PREFIX as OPPORTUNITY
from report_personal_opportunity_calibration import aggregate as aggregate_calibration, PREFIX as CALIBRATION

PACKAGE = "com.music.aria.data.listening."
SPARSE_SUITE = PACKAGE + "LabRoomPairedEvaluatorTest"
POLARITY_SUITE = PACKAGE + "LabPersonalPolarityRoomTest"
CALIBRATION_SUITE = PACKAGE + "LabPersonalOpportunityCalibrationTest"
MAX_XML_BYTES = 16 * 1024 * 1024
ROW = re.compile(r"[A-Z0-9_,.eE+\-]+")


def extract(directory, suite, prefixes):
    path = directory / ("TEST-" + suite + ".xml")
    with path.open("rb") as stream:
        raw = stream.read(MAX_XML_BYTES + 1)
    if len(raw) > MAX_XML_BYTES:
        raise ValueError("JUnit evidence exceeds size bound")
    # Gradle writes UTF-8; disallow DTDs/entities and unexpected encodings.
    document = raw.decode("utf-8")
    if "\x00" in document or re.search(r"<!\s*(?:DOCTYPE|ENTITY)", document, re.I):
        raise ValueError("unsupported JUnit XML declaration")
    root = ET.fromstring(document)
    if root.tag != "testsuite" or root.get("name") != suite:
        raise ValueError("unexpected JUnit suite identity")
    cases = root.findall("testcase")
    if not cases or int(root.get("tests", "-1")) != len(cases):
        raise ValueError("incomplete JUnit suite")
    if any(int(root.get(key, "-1")) != 0 for key in ("failures", "errors", "skipped")):
        raise ValueError("JUnit suite did not pass completely")
    for case in cases:
        if case.get("classname") != suite or any(
            case.find(tag) is not None for tag in ("failure", "error", "skipped")
        ):
            raise ValueError("unexpected or unsuccessful JUnit testcase")
    # Gradle may record output per suite or per test. Ignore stderr,
    # non-metric stdout and all properties; never publish the XML itself.
    output = root.findall("system-out") + [
        node for case in cases for node in case.findall("system-out")
    ]
    rows = []
    for node in output:
        if len(node):
            raise ValueError("unexpected nested JUnit stdout")
        for line in (node.text or "").splitlines():
            line = line.strip()
            if not line.startswith(prefixes):
                continue
            if len(line) > 512 or ROW.fullmatch(line) is None:
                raise ValueError("malformed aggregate evidence row")
            rows.append(line)
    return rows


def report(directory):
    sparse = extract(directory, SPARSE_SUITE, (V1, NOISE, DEPTH, EXPOSURE, OPPORTUNITY))
    polarity = extract(directory, POLARITY_SUITE, (POLARITY,))
    calibration = extract(directory, CALIBRATION_SUITE, (CALIBRATION,))
    return {
        "status": "SYNTHETIC_ANDROID_LAB_EVIDENCE_VALIDATED",
        "sparse_v1": aggregate_v1(sparse),
        "sparse_v2": aggregate_v2(sparse),
        "capped_polarity": aggregate_polarity(polarity),
        "discovery_opportunity": aggregate_opportunity(sparse),
        "independent_opportunity_calibration": aggregate_calibration(calibration),
        "limitations": [
            "JUnit aggregate metrics only; no raw history, recording identifiers or XML",
            "no real-user satisfaction estimate or production activation",
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("junit_directory", type=Path)
    args = parser.parse_args()
    try:
        result = report(args.junit_directory)
    except (OSError, ValueError, ET.ParseError):
        # XML and parse errors can contain arbitrary stdout. Emit only a
        # fixed failure message, never raw exception text or candidate data.
        parser.exit(1, "Recommendation lab evidence missing or invalid.\n")
    print(json.dumps(result, indent=2, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()

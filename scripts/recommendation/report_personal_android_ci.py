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
from report_personal_artist_room import aggregate as aggregate_artist_room, PREFIXES as ARTIST_ROOM
from report_personal_semantic_contrast import (
    aggregate as aggregate_semantic_contrast,
    PREFIX as SEMANTIC_CONTRAST,
    OVERLAP_PREFIX as SEMANTIC_OVERLAP,
    COPY_PREFIX as SEMANTIC_COPY,
)

PACKAGE = "com.music.aria.data.listening."
SPARSE_SUITE = PACKAGE + "LabRoomPairedEvaluatorTest"
POLARITY_SUITE = PACKAGE + "LabPersonalPolarityRoomTest"
CALIBRATION_SUITE = PACKAGE + "LabPersonalOpportunityCalibrationTest"
ARTIST_ROOM_SUITE = PACKAGE + "LabPersonalArtistEvidenceRoomTest"
SEMANTIC_CONTRAST_SUITE = PACKAGE + "LabPersonalSemanticContrastCalibrationTest"
READ_COST_SUITE = PACKAGE + "LabPersonalRankerReadCostTest"
READ_COST = "ARIA_PERSONAL_ROOM_READ_COST_V1,"
MAX_XML_BYTES = 16 * 1024 * 1024
ROW = re.compile(r"[A-Z0-9_,.eE+\-]+")
CLEAN_CASE = "ARIA_PERSONAL_CLEAN_CASE_V1,"
CLEAN_FIRST_LOSS = "ARIA_PERSONAL_CLEAN_FIRST_LOSS_V1,"
CLEAN_GENRES = {"Indie Pop", "Alternative Rock", "House", "Jazz Fusion"}
SYNTHETIC_ID = re.compile(r"opportunity-v1-\d{4}")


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
            if line.startswith((CLEAN_CASE, CLEAN_FIRST_LOSS)):
                if suite != CALIBRATION_SUITE or len(line) > 512:
                    raise ValueError("unexpected per-choice evidence")
                _parse_clean_detail(line)
                rows.append(line)
                continue
            if not line.startswith(prefixes):
                continue
            if len(line) > 512 or ROW.fullmatch(line) is None:
                raise ValueError("malformed aggregate evidence row")
            rows.append(line)
    return rows



def _parse_clean_detail(line):
    cells = line.split(",")
    if cells[0] == CLEAN_CASE[:-1]:
        if len(cells) != 14 or cells[1] != "1":
            raise ValueError("invalid CLEAN per-choice row")
        ordinal = int(cells[2])
        recording_id, artist_id, genre = cells[3:6]
        baseline_rank, personal_rank, projected_rank = map(int, cells[6:9])
        promoted_id, promoted_artist, promoted_genre = cells[9:12]
        source_rank = int(cells[12])
        cause = cells[13]
        if ordinal not in range(1, 9) or SYNTHETIC_ID.fullmatch(recording_id) is None:
            raise ValueError("invalid CLEAN target identity")
        if artist_id != "artist:" + recording_id or genre not in CLEAN_GENRES:
            raise ValueError("invalid CLEAN target metadata")
        if not (1 <= baseline_rank <= 1024 and 1 <= personal_rank <= 1008 and
                1 <= projected_rank <= 1008):
            raise ValueError("invalid CLEAN rank")
        if promoted_id:
            if (SYNTHETIC_ID.fullmatch(promoted_id) is None or
                    promoted_artist != "artist:" + promoted_id or promoted_genre not in CLEAN_GENRES or
                    source_rank not in range(11, 1009)):
                raise ValueError("invalid promoted candidate identity")
            if promoted_id == recording_id:
                expected = 5 if personal_rank == source_rank else -1
                expected_cause = "UNCHANGED_OR_PROMOTED"
            elif 5 <= personal_rank < source_rank:
                expected = personal_rank + 1
                expected_cause = "DISPLACED_BY_SLOT_5_INSERTION"
            else:
                expected = personal_rank
                expected_cause = "UNCHANGED_OR_PROMOTED"
        else:
            if promoted_artist or promoted_genre or source_rank != 0:
                raise ValueError("incomplete absent-promotion metadata")
            expected = personal_rank
            expected_cause = "UNCHANGED_OR_PROMOTED"
        if projected_rank != expected or cause != expected_cause:
            raise ValueError("CLEAN rank change does not match one slot-five insertion")
        return {
            "choice": ordinal, "recording_id": recording_id, "artist_id": artist_id,
            "genre": genre, "native_rank": baseline_rank, "personalized_rank": personal_rank,
            "experimental_rank": projected_rank,
            "promoted_recording_id": promoted_id or None,
            "promoted_artist_id": promoted_artist or None,
            "promoted_genre": promoted_genre or None,
            "promoted_from_rank": source_rank or None, "cause": cause,
        }
    if cells[0] == CLEAN_FIRST_LOSS[:-1]:
        if len(cells) != 7 or cells[1] != "1":
            raise ValueError("invalid CLEAN first-loss row")
        ordinal = int(cells[2])
        recording_id = cells[3]
        baseline_rank, personal_rank, projected_rank = map(int, cells[4:7])
        if (ordinal not in range(1, 9) or SYNTHETIC_ID.fullmatch(recording_id) is None or
                not 1 <= baseline_rank <= 1024 or not 1 <= personal_rank < 1008 or
                projected_rank != personal_rank + 1):
            raise ValueError("invalid CLEAN first-loss identity or ranks")
        return {"choice": ordinal, "recording_id": recording_id, "native_rank": baseline_rank,
                "personalized_rank": personal_rank, "experimental_rank": projected_rank}
    raise ValueError("unknown CLEAN detail row")


def _clean_displacement(rows, metrics):
    choices = [_parse_clean_detail(row) for row in rows if row.startswith(CLEAN_CASE)]
    markers = [_parse_clean_detail(row) for row in rows if row.startswith(CLEAN_FIRST_LOSS)]
    if len(choices) != 8 or sorted(row["choice"] for row in choices) != list(range(1, 9)):
        raise ValueError("expected eight unique CLEAN per-choice rows")
    if len(markers) != 1:
        raise ValueError("expected exactly one CLEAN first-loss marker")
    losses = [row for row in choices if row["experimental_rank"] > row["personalized_rank"]]
    if len(losses) != metrics["projection_losses"] or not losses:
        raise ValueError("CLEAN per-choice losses do not reconcile with aggregate")
    first = min(losses, key=lambda row: row["choice"])
    if markers[0] != {key: first[key] for key in
                      ("choice", "recording_id", "native_rank", "personalized_rank", "experimental_rank")}:
        raise ValueError("CLEAN first-loss marker does not match the first displaced choice")
    return {"first_displaced_choice": first, "choices": choices,
            "rule": "One unsigned candidate is inserted at position 5; existing entries from position 5 through source_rank-1 shift down exactly one."}


def _read_cost(rows):
    expected = {("SPARSE", 128): (8, 64), ("COLD", 500): (0, 500),
                ("COLD", 2000): (0, 500), ("COLD", 10000): (0, 500)}
    observed = {}
    for row in rows:
        cells = row.split(",")
        if len(cells) != 7 or cells[0] != READ_COST[:-1]:
            raise ValueError("invalid Room read-cost row")
        condition = cells[1]
        if any(re.fullmatch(r"0|[1-9][0-9]{0,6}", cell) is None for cell in cells[2:]):
            raise ValueError("invalid Room read-cost count")
        count, eventful, chunk, point, grouped = map(int, cells[2:])
        key = (condition, count)
        if key not in expected or key in observed or (eventful, chunk) != expected[key]:
            raise ValueError("unexpected or duplicate Room read-cost scenario")
        if point != 5 * count or grouped != 4 * ((count + chunk - 1) // chunk) + eventful:
            raise ValueError("Room read-cost counts do not reconcile")
        observed[key] = {
            "condition": condition, "unique_candidates": count, "eventful_candidates": eventful,
            "chunk_size": chunk, "point_selects": point, "grouped_selects": grouped,
        }
    if observed.keys() != expected.keys():
        raise ValueError("incomplete Room read-cost matrix")
    return {
        "status": "SYNTHETIC_ROOM_SELECT_COUNTS_ONLY",
        "scenarios": [observed[key] for key in expected],
        "limitations": "QueryCallback SELECT counts include Room bookkeeping; not physical latency, memory or writer impact.",
    }


def report(directory):
    read_cost = _read_cost(extract(directory, READ_COST_SUITE, (READ_COST,)))
    sparse = extract(directory, SPARSE_SUITE, (V1, NOISE, DEPTH, EXPOSURE, OPPORTUNITY))
    polarity = extract(directory, POLARITY_SUITE, (POLARITY,))
    calibration = extract(directory, CALIBRATION_SUITE, (CALIBRATION, CLEAN_CASE, CLEAN_FIRST_LOSS))
    artist_room = extract(directory, ARTIST_ROOM_SUITE, ARTIST_ROOM)
    semantic_contrast = extract(
        directory, SEMANTIC_CONTRAST_SUITE, (SEMANTIC_CONTRAST, SEMANTIC_OVERLAP, SEMANTIC_COPY),
    )
    calibration_metrics = [row for row in calibration if row.startswith(CALIBRATION)]
    calibration_result = aggregate_calibration(calibration_metrics)["result"]
    clean_displacement = _clean_displacement(calibration, calibration_result)
    return {
        "status": "SYNTHETIC_ANDROID_LAB_EVIDENCE_VALIDATED",
        "sparse_v1": aggregate_v1(sparse),
        "sparse_v2": aggregate_v2(sparse),
        "capped_polarity": aggregate_polarity(polarity),
        "artist_room": aggregate_artist_room(artist_room),
        "room_read_cost": read_cost,
        "semantic_contrast": aggregate_semantic_contrast(semantic_contrast),
        "discovery_opportunity": aggregate_opportunity(sparse),
        "independent_opportunity_calibration": {
            **aggregate_calibration(calibration_metrics),
            "first_clean_displacement": clean_displacement,
        },
        "limitations": [
            "only synthetic fixture recording/artist identifiers are retained; no raw history or JUnit XML",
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

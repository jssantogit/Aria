"""Validate synthetic semantic-contrast calibration (not recommendation satisfaction)."""

PREFIX = "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,"
CONDITIONS = ("CLEAN", "SPARSE", "NOISY", "RANDOMIZED_NOISY", "ABSENT")

# Exact aggregate contract for 100 deterministic seeds and 11 eligible choices/seed.
EXPECTED = {
    "CLEAN": (100, 1100, 700, 400, 700, 400, 0, 700, 0, 0, 400),
    "SPARSE": (100, 1100, 700, 400, 204, 95, 801, 195, 9, 505, 391),
    "NOISY": (100, 1100, 700, 400, 410, 511, 179, 385, 25, 315, 375),
    "RANDOMIZED_NOISY": (100, 1100, 700, 400, 326, 595, 179, 271, 55, 429, 345),
    "ABSENT": (100, 1100, 700, 400, 0, 0, 1100, 0, 0, 700, 400),
}


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 14 or cells[:2] != [PREFIX[:-1], "1"]:
        raise ValueError("invalid semantic-contrast aggregate row")
    condition = cells[2]
    if condition not in EXPECTED:
        raise ValueError("unknown semantic-contrast metadata condition")
    values = tuple(map(int, cells[3:]))
    if values != EXPECTED[condition]:
        raise ValueError("semantic-contrast counts differ from the fixed synthetic contract")

    (seeds, candidate_cases, unseeded_cases, known_style_cases,
     supported, familiar, unknown, true_positive, false_positive,
     false_negative, true_negative) = values
    if candidate_cases != unseeded_cases + known_style_cases:
        raise ValueError("semantic-contrast candidate classes do not reconcile")
    if supported + familiar + unknown != candidate_cases:
        raise ValueError("semantic-contrast statuses do not reconcile")
    if true_positive + false_positive != supported:
        raise ValueError("semantic-contrast supported predictions do not reconcile")
    if false_negative + true_negative != familiar + unknown:
        raise ValueError("semantic-contrast rejected predictions do not reconcile")
    if true_positive + false_negative != unseeded_cases:
        raise ValueError("semantic-contrast unseeded labels do not reconcile")
    if false_positive + true_negative != known_style_cases:
        raise ValueError("semantic-contrast known-style labels do not reconcile")

    return {
        "condition": condition,
        "seeds": seeds,
        "candidate_cases": candidate_cases,
        "latent_unseeded_style_cases": unseeded_cases,
        "known_style_cases": known_style_cases,
        "supported": supported,
        "familiar": familiar,
        "unknown": unknown,
        "true_positive": true_positive,
        "false_positive": false_positive,
        "false_negative": false_negative,
        "true_negative": true_negative,
        "precision": true_positive / supported if supported else None,
        "recall": true_positive / unseeded_cases,
        "unknown_rate": unknown / candidate_cases,
        "false_positive_rate": false_positive / known_style_cases,
        "false_negative_rate": false_negative / unseeded_cases,
    }


def aggregate(lines):
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    if len(rows) != len(CONDITIONS) or {row["condition"] for row in rows} != set(CONDITIONS):
        raise ValueError("expected exactly one row for each semantic-contrast condition")
    by_condition = {row["condition"]: row for row in rows}
    clean = by_condition["CLEAN"]
    candidate_cases = clean["candidate_cases"]
    unseeded_cases = clean["latent_unseeded_style_cases"]
    known_style_cases = clean["known_style_cases"]
    return {
        "status": "SYNTHETIC_SEMANTIC_CONTRAST_DIAGNOSTIC_ONLY",
        "naive_unrated_unheard_baseline": {
            "rule": "treat every unheard, unrated, directionally neutral candidate as novel",
            "candidate_cases": candidate_cases,
            "true_positive": unseeded_cases,
            "false_positive": known_style_cases,
            "precision": unseeded_cases / candidate_cases,
            "recall": 1.0,
        },
        "conditions": {condition: by_condition[condition] for condition in CONDITIONS},
        "limitations": [
            "fixed synthetic four-style catalog; 100 deterministic metadata seeds per condition",
            "latent unseeded-style labels are evaluation-only and never enter lane selection",
            "semantic metadata contrast is not acoustic novelty, positive preference or human relevance",
            "SUPPORTED means only evidence-backed semantic contrast from complete labels and independent canonical artists",
            "no real listening history, user satisfaction estimate or production activation",
        ],
    }

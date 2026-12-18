"""Validate synthetic semantic-contrast calibration (not recommendation satisfaction)."""

PREFIX = "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,"
CONDITIONS = ("CLEAN", "SPARSE", "NOISY", "RANDOMIZED_NOISY", "ABSENT")
OVERLAP_PREFIX = "ARIA_PERSONAL_SEMANTIC_OVERLAP_V1,"
OVERLAP_CONDITION = "BRIDGED_DARKWAVE_RANDOMIZED_NOISY"
OVERLAP_EXPECTED = (100, 1100, 300, 800, 204, 717, 179, 96, 108, 204, 692)
COPY_PREFIX = "ARIA_PERSONAL_SEMANTIC_COPY_V1,"
COPY_EXPECTED = {
    "SHARED_CORRUPTION_STREAM": (100, 1100, 300, 800, 204, 717, 179, 96, 108, 204, 692),
    "INDEPENDENT_CORRUPTION_STREAMS": (100, 1100, 300, 800, 8, 14, 1078, 4, 4, 296, 796),
}

# Exact aggregate contract for 100 deterministic seeds and 11 eligible choices/seed.
EXPECTED = {
    "CLEAN": (100, 1100, 700, 400, 700, 400, 0, 700, 0, 0, 400),
    "SPARSE": (100, 1100, 700, 400, 204, 95, 801, 195, 9, 505, 391),
    "NOISY": (100, 1100, 700, 400, 410, 511, 179, 385, 25, 315, 375),
    "RANDOMIZED_NOISY": (100, 1100, 700, 400, 352, 569, 179, 287, 65, 413, 335),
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



def parse_overlap(line):
    cells = line.strip().split(",")
    if len(cells) != 14 or cells[:2] != [OVERLAP_PREFIX[:-1], "1"]:
        raise ValueError("invalid overlapping-taxonomy aggregate row")
    if cells[2] != OVERLAP_CONDITION:
        raise ValueError("unknown overlapping-taxonomy fixture")
    values = tuple(map(int, cells[3:]))
    if values != OVERLAP_EXPECTED:
        raise ValueError("overlapping-taxonomy counts differ from the clean-oracle contract")

    (seeds, candidate_cases, oracle_contrastive, oracle_familiar,
     supported, familiar, unknown, true_positive, false_positive,
     false_negative, true_negative) = values
    if candidate_cases != oracle_contrastive + oracle_familiar:
        raise ValueError("overlap clean-oracle classes do not reconcile")
    if supported + familiar + unknown != candidate_cases:
        raise ValueError("overlap prediction statuses do not reconcile")
    if true_positive + false_positive != supported:
        raise ValueError("overlap supported predictions do not reconcile")
    if false_negative + true_negative != familiar + unknown:
        raise ValueError("overlap rejected predictions do not reconcile")
    if true_positive + false_negative != oracle_contrastive:
        raise ValueError("overlap clean-oracle contrastive labels do not reconcile")
    if false_positive + true_negative != oracle_familiar:
        raise ValueError("overlap clean-oracle familiar labels do not reconcile")

    return {
        "condition": OVERLAP_CONDITION,
        "seeds": seeds,
        "candidate_cases": candidate_cases,
        "clean_oracle_contrastive": oracle_contrastive,
        "clean_oracle_familiar": oracle_familiar,
        "supported": supported,
        "familiar": familiar,
        "unknown": unknown,
        "true_positive": true_positive,
        "false_positive": false_positive,
        "false_negative": false_negative,
        "true_negative": true_negative,
        "precision": true_positive / supported if supported else None,
        "recall": true_positive / oracle_contrastive if oracle_contrastive else None,
        "unknown_rate": unknown / candidate_cases,
        "false_positive_rate": false_positive / oracle_familiar if oracle_familiar else None,
        "false_negative_rate": false_negative / oracle_contrastive if oracle_contrastive else None,
        "oracle_scope": "clean synthetic overlapping metadata; not human relevance or acoustic truth",
    }



def parse_copy(line):
    cells = line.strip().split(",")
    if len(cells) != 14 or cells[:2] != [COPY_PREFIX[:-1], "1"]:
        raise ValueError("invalid semantic copy-agreement row")
    scenario = cells[2]
    if scenario not in COPY_EXPECTED:
        raise ValueError("unknown semantic copy-agreement scenario")
    values = tuple(map(int, cells[3:]))
    if values != COPY_EXPECTED[scenario]:
        raise ValueError("semantic copy-agreement counts differ from the fixed synthetic contract")

    (seeds, candidate_cases, oracle_contrastive, oracle_familiar,
     supported, familiar, unknown, true_positive, false_positive,
     false_negative, true_negative) = values
    if candidate_cases != oracle_contrastive + oracle_familiar:
        raise ValueError("copy-agreement oracle classes do not reconcile")
    if supported + familiar + unknown != candidate_cases:
        raise ValueError("copy-agreement prediction statuses do not reconcile")
    if true_positive + false_positive != supported:
        raise ValueError("copy-agreement supported predictions do not reconcile")
    if false_negative + true_negative != familiar + unknown:
        raise ValueError("copy-agreement rejected predictions do not reconcile")
    if true_positive + false_negative != oracle_contrastive:
        raise ValueError("copy-agreement contrastive labels do not reconcile")
    if false_positive + true_negative != oracle_familiar:
        raise ValueError("copy-agreement familiar labels do not reconcile")

    return {
        "scenario": scenario,
        "seeds": seeds,
        "candidate_cases": candidate_cases,
        "clean_oracle_contrastive": oracle_contrastive,
        "clean_oracle_familiar": oracle_familiar,
        "supported": supported,
        "familiar": familiar,
        "unknown": unknown,
        "true_positive": true_positive,
        "false_positive": false_positive,
        "false_negative": false_negative,
        "true_negative": true_negative,
        "precision": true_positive / supported if supported else None,
        "recall": true_positive / oracle_contrastive if oracle_contrastive else None,
        "unknown_rate": unknown / candidate_cases,
        "false_positive_rate": false_positive / oracle_familiar if oracle_familiar else None,
        "false_negative_rate": false_negative / oracle_contrastive if oracle_contrastive else None,
        "copy_model": "two synthetic copies with shared or independent deterministic corruption streams",
    }


def aggregate(lines):
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    if len(rows) != len(CONDITIONS) or {row["condition"] for row in rows} != set(CONDITIONS):
        raise ValueError("expected exactly one row for each semantic-contrast condition")
    by_condition = {row["condition"]: row for row in rows}
    overlap_rows = [parse_overlap(line[line.index(OVERLAP_PREFIX):])
                    for line in lines if OVERLAP_PREFIX in line]
    if len(overlap_rows) != 1:
        raise ValueError("expected exactly one overlapping-taxonomy semantic-contrast row")
    copy_rows = [parse_copy(line[line.index(COPY_PREFIX):])
                 for line in lines if COPY_PREFIX in line]
    if len(copy_rows) != len(COPY_EXPECTED) or {row["scenario"] for row in copy_rows} != set(COPY_EXPECTED):
        raise ValueError("expected exactly one row for each semantic copy-agreement scenario")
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
        "overlapping_taxonomy": overlap_rows[0],
        "copy_agreement_stress": {row["scenario"]: row for row in copy_rows},
        "limitations": [
            "fixed synthetic four-style catalog; 100 deterministic metadata seeds per condition",
            "latent unseeded-style labels are evaluation-only and never enter lane selection",
            "semantic metadata contrast is not acoustic novelty, positive preference or human relevance",
            "SUPPORTED means only evidence-backed semantic contrast from complete labels and independent canonical artists",
            "no real listening history, user satisfaction estimate or production activation",
            "overlapping-taxonomy oracle uses clean synthetic labels and is not human or acoustic ground truth",
            "copy-agreement stress uses synthetic shared/independent corruption streams, not actual provider independence",
            "identical shared catalog errors can pass copy agreement; agreement does not prove label correctness or provenance",
        ],
    }

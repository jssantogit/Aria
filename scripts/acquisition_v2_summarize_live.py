"""Aggregate already collected, sanitized V1/V2 live telemetry.
Selection agreement is not independently judged correctness.
No audio, paths, filenames, peer identifiers, or network access.
"""
import argparse
import collections
import csv
import json
from pathlib import Path

RELATIONS = {"SAME_OFFER", "DIFFERENT_OFFER", "V1_ONLY", "V2_ONLY",
             "BOTH_ABSTAIN", "NOT_EVALUATED"}
CONTROL_IDS = {"straykids_gods_menu", "illit_magnetic", "exo_growl",
               "illit_tick_tack", "whitney_i_will_always_love_you", "taeyeon_i"}
PENDING_IDS = {"seventeen_very_nice", "lesserafim_antifragile", "gaga_bad_romance",
               "mj_bad", "exo_love_shot", "adele_hello", "rihanna_umbrella",
               "beyonce_halo", "prince_purple_rain"}

LABEL_DIAGNOSTICS = {"NOT_EVALUATED", "BASELINE_COMPATIBLE", "NORMALIZED_COMPATIBLE",
                     "UNSAFE_LABEL", "ARTIST_CONFLICT", "TITLE_UNPROVEN",
                     "ARTIST_UNPROVEN", "POSITION_OR_LABEL_UNPROVEN"}

def label_diagnostics(root, cases):
    # Older runs lacked diagnostic fields; distinguish that from zero failures.
    if not any("normalized_reason" in row for row in cases.values()):
        return None
    if not all("normalized_reason" in row for row in cases.values()):
        raise ValueError("Mixed diagnostic schemas")
    counts = {case: collections.Counter() for case in cases}
    seen = {case: set() for case in cases}
    for report in sorted(root.glob("*/acquisition-live-report.tsv")):
        with report.open(newline="", encoding="utf-8") as stream:
            local = {row["case"] for row in csv.DictReader(stream, delimiter="\t")}
        audit = report.parent / "acquisition-live-candidates.jsonl"
        with audit.open(encoding="utf-8") as stream:
            for line in stream:
                item = json.loads(line)
                case = item["case"]
                ordinal = item["candidate"]
                diagnostic = item["label_diagnostic"]
                if case not in local or type(ordinal) is not int or ordinal < 1 or ordinal in seen[case]:
                    raise ValueError("Unexpected or duplicate candidate")
                if diagnostic not in LABEL_DIAGNOSTICS:
                    raise ValueError("Unknown label diagnostic")
                eligible = item["v2_identity"] == "ELIGIBLE" and item["v2_quality"] == "ELIGIBLE"
                expected = cases[case]["normalized_reason"] != "NOT_EVALUATED" and eligible
                if (diagnostic != "NOT_EVALUATED") != expected:
                    raise ValueError("Diagnostic scope mismatch")
                seen[case].add(ordinal)
                counts[case][diagnostic] += 1
    result = {}
    for case, row in cases.items():
        observed = int(row["observed"])
        if seen[case] != set(range(1, observed + 1)):
            raise ValueError("Incomplete candidate audit")
        result[case] = {
            "observed": observed,
            "evaluated": observed - counts[case]["NOT_EVALUATED"],
            "normalized_reason": row["normalized_reason"],
            "label_counts": dict(sorted(counts[case].items())),
        }
    return result

def canonical_recovery_diagnostics(root, cases):
    """Separate contextual and cohort decisions from ordinary V1/V2 counts."""
    from acquisition_v2_validate_recovery import validate
    result = {}
    for report in sorted(root.glob("*/acquisition-live-report.tsv")):
        directory = report.parent
        recovery_path = directory / "acquisition-live-recovery.tsv"
        candidate_path = directory / "acquisition-live-recovery-candidates.tsv"
        if not recovery_path.exists() and not candidate_path.exists():
            continue
        if not recovery_path.is_file() or not candidate_path.is_file():
            raise ValueError("Incomplete canonical recovery audit")
        def read(path):
            with path.open(newline="", encoding="utf-8") as stream:
                return list(csv.DictReader(stream, delimiter="\t"))
        local = read(report)
        ids = [row["case"] for row in local]
        if len(ids) != 1 or ids[0] not in cases or ids[0] in result:
            raise ValueError("Unexpected canonical recovery scope")
        case = ids[0]
        observed = int(cases[case]["observed"])
        recovery = read(recovery_path)
        candidates = read(candidate_path)
        try:
            checked = validate(ids, observed, recovery, candidates)
        except (AssertionError, KeyError, TypeError, ValueError) as exc:
            raise ValueError("Invalid canonical recovery audit") from exc
        row = recovery[0]
        eligible = {}
        missing = collections.Counter()
        for stage in ("initial", "final"):
            eligible[stage] = sum(
                item[stage+"_identity"] == item[stage+"_quality"] == "ELIGIBLE"
                for item in candidates)
        for item in candidates:
            if item["final_quality"] == "ELIGIBLE" and item["final_conflicts"] == "NONE":
                if item["final_unknown"] != "NONE":
                    missing[item["final_unknown"]] += 1
        result[case] = {
            "observed": observed,
            "initial_status": row["initial_status"],
            "final_status": row["final_status"],
            "reason": row["reason"],
            "eligible_initial": eligible["initial"],
            "eligible_final": eligible["final"],
            "quality_eligible_missing_evidence": dict(sorted(missing.items())),
            "planned": int(row["planned"]),
            "inspected": int(row["inspected"]),
            "context_changes": checked["context_changes"],
            "canonical_provisional": int(row["selected_ordinal"]) > 0,
            "cohort_reason": row["cohort_reason"],
            "cohort_provisional": checked["cohort_ordinal"] > 0,
            "correctness": "NOT_INDEPENDENTLY_JUDGED",
        }
    return result

def aggregate(root):
    cases = {}
    for report in sorted(root.glob("*/acquisition-live-report.tsv")):
        with report.open(newline="", encoding="utf-8") as stream:
            for row in csv.DictReader(stream, delimiter="\t"):
                case = row["case"]
                if case in cases or row["v2_relation"] not in RELATIONS:
                    raise ValueError("Duplicate case or invalid comparison")
                if not 0 <= int(row["observed"]) <= 512:
                    raise ValueError("Invalid observation count")
                cases[case] = row
    if not cases:
        raise ValueError("No case rows")
    with (root / "run-status.tsv").open(newline="", encoding="utf-8") as stream:
        runs = list(csv.DictReader(stream, delimiter="\t"))
    if (not runs or len({r["corpus"] for r in runs}) != len(runs)
            or any(r["status"] not in {"OBSERVED", "NO_PEER_OBSERVATIONS"} for r in runs)):
        raise ValueError("Incomplete or failed source runs")
    if {r["corpus"] for r in runs} != {p.parent.name for p in root.glob("*/acquisition-live-report.tsv")}:
        raise ValueError("Missing source reports")
    def group(rows):
        relations = collections.Counter()
        reasons = collections.Counter()
        discovery = collections.Counter()
        for row in rows:
            relation = row["v2_relation"]
            count = int(row["observed"])
            discovery[row["search"]] += 1
            if count == 0:
                relations["NO_RETAINED_OFFERS"] += 1
            elif row["truncated"] == "1":
                relations["TRUNCATED"] += 1
            else:
                relations[relation] += 1
                if relation in {"V1_ONLY", "BOTH_ABSTAIN"}:
                    reasons[row["v2_reason"]] += 1
        lossless = collections.Counter(r.get("lossless_relation", "NOT_RECORDED") for r in rows)
        lossless_reasons = collections.Counter(r.get("lossless_reason", "NOT_RECORDED") for r in rows)
        variants = collections.Counter(r.get("variant_relation", "NOT_RECORDED") for r in rows)
        variant_reasons = collections.Counter(r.get("variant_reason", "NOT_RECORDED") for r in rows)
        normalized = collections.Counter(r.get("normalized_relation", "NOT_RECORDED") for r in rows)
        normalized_reasons = collections.Counter(r.get("normalized_reason", "NOT_RECORDED") for r in rows)
        quarantine = collections.Counter(r.get("quarantine_relation", "NOT_RECORDED") for r in rows)
        quarantine_reasons = collections.Counter(r.get("quarantine_reason", "NOT_RECORDED") for r in rows)
        standard_rate = collections.Counter(r.get("standard_rate_relation", "NOT_RECORDED") for r in rows)
        standard_rate_reasons = collections.Counter(r.get("standard_rate_reason", "NOT_RECORDED") for r in rows)
        return {
            "standard_rate_comparison": dict(sorted(standard_rate.items())),
            "standard_rate_reasons": dict(sorted(standard_rate_reasons.items())),
            "standard_rate_combined_provisional": sum(r["v2_status"] == "PROVISIONAL" or r.get("standard_rate_reason") == "COMPATIBLE_DECLARATIONS" for r in rows),
            "standard_rate_increment_over_quarantine": sum(r.get("standard_rate_reason") == "COMPATIBLE_DECLARATIONS" and r.get("quarantine_reason") != "COMPATIBLE_DECLARATIONS" for r in rows),
            "quarantine_comparison": dict(sorted(quarantine.items())),
            "quarantine_reasons": dict(sorted(quarantine_reasons.items())),
            "quarantine_combined_provisional": sum(r["v2_status"] == "PROVISIONAL" or r.get("quarantine_reason") == "COMPATIBLE_DECLARATIONS" for r in rows),
            "quarantine_increment_over_normalized": sum(r.get("quarantine_reason") == "COMPATIBLE_DECLARATIONS" and r.get("normalized_reason") != "COMPATIBLE_DECLARATIONS" for r in rows),
            "normalized_comparison": dict(sorted(normalized.items())),
            "normalized_reasons": dict(sorted(normalized_reasons.items())),
            "normalized_combined_provisional": sum(r["v2_status"] == "PROVISIONAL" or r.get("normalized_reason") == "COMPATIBLE_DECLARATIONS" for r in rows),
            "variant_comparison": dict(sorted(variants.items())),
            "variant_reasons": dict(sorted(variant_reasons.items())),
            "variant_additional_provisional": sum(r.get("variant_reason") == "COMPATIBLE_DECLARATIONS" for r in rows),
            "variant_combined_provisional": sum(r["v2_status"] == "PROVISIONAL" or r.get("variant_reason") == "COMPATIBLE_DECLARATIONS" for r in rows),
            "lossless_comparison": dict(sorted(lossless.items())),
            "lossless_reasons": dict(sorted(lossless_reasons.items())),
            "lossless_additional_provisional": sum(r.get("lossless_reason") == "COMPATIBLE_DECLARATIONS" for r in rows),
            "cases": len(rows),
            "discovery": dict(sorted(discovery.items())),
            "comparison": dict(sorted(relations.items())),
            "v1_selected": sum(r["decision"] == "SELECTED" for r in rows),
            "v2_provisional": sum(r["v2_status"] == "PROVISIONAL" for r in rows),
            "v2_nonselection_reasons": dict(sorted(reasons.items())),
            "planned_probes": sum(int(r["v2_planned_probes"]) for r in rows),
        }
    result = {"schema": 1, "correctness": "NOT_INDEPENDENTLY_JUDGED",
              "all": group(list(cases.values()))}
    if set(cases) == CONTROL_IDS:
        result["controls"] = group([cases[k] for k in sorted(CONTROL_IDS)])
    if set(cases) == CONTROL_IDS | PENDING_IDS:
        result["controls"] = group([cases[k] for k in sorted(CONTROL_IDS)])
        result["pending"] = group([cases[k] for k in sorted(PENDING_IDS)])
    diagnostics = label_diagnostics(root, cases)
    if diagnostics is not None:
        result["label_diagnostics_by_case"] = diagnostics
    canonical = canonical_recovery_diagnostics(root, cases)
    if canonical:
        result["canonical_recovery_by_case"] = canonical
    return result

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    args = parser.parse_args()
    report = aggregate(args.root)
    output = args.root / "v2-comparison.json"
    output.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n",
                      encoding="utf-8")
    print(json.dumps(report, sort_keys=True))

if __name__ == "__main__":
    main()

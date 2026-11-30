#!/usr/bin/env bash
set -euo pipefail
umask 077
# Do not enable xtrace. Credentials never become Gradle properties, APK
# resources, instrumentation arguments, uploaded files or command-line values.
if [[ -z "${SLSK_USER:-}" || -z "${SLSK_PASS:-}" ]]; then
  echo 'Soulseek CI credentials missing (configure the workflow secret aliases).'
  exit 1
fi
cases="${ARIA_LIVE_CASES:-}"
corpus="${ARIA_LIVE_CORPUS:-kpop1}"
names="${ARIA_LIVE_NAMES:-false}"
recovery="${ARIA_LIVE_RECOVERY:-false}"
[[ "$recovery" == true || "$recovery" == false ]] || exit 1
if [[ "$recovery" == true && ( "$corpus" != kpop1 || "$cases" != seventeen_very_nice ) ]]; then
  echo "Contextual recovery requires the single reviewed reference case."
  exit 1
fi
[[ "$corpus" == kpop1 || "$corpus" == mixed2 || "$corpus" == mixed3 ]] || exit 1
[[ "$names" == true || "$names" == false ]] || exit 1
if [[ -n "$cases" && ! "$cases" =~ ^[a-z0-9_]+(,[a-z0-9_]+)*$ ]]; then
  echo 'Invalid corpus case IDs.'
  exit 1
fi
source scripts/acquisition_live_install.sh
aria_install_live_apks
raw="$(mktemp)"
cleanup() {
  adb shell run-as com.dev.aria rm -f files/aria-live-credentials >/dev/null 2>&1 || true
  adb shell pm clear com.dev.aria >/dev/null 2>&1 || true
  rm -f "$raw"
}
trap cleanup EXIT
adb shell run-as com.dev.aria mkdir -p files
python3 -c 'import os,sys; sys.stdout.buffer.write(os.environ["SLSK_USER"].encode()+b"\0"+os.environ["SLSK_PASS"].encode())' |
  adb exec-in "run-as com.dev.aria sh -c 'cat > files/aria-live-credentials'"
unset SLSK_USER SLSK_PASS
# Do not expose raw instrumentation output or logcat. Only typed counters
# from the focused test are retained and published.
set +e
adb shell am instrument -w -r -e aria_live_corpus "$corpus" -e aria_live_names "$names" -e aria_live_recovery "$recovery" -e aria_live_cases "${cases:-all}" -e class com.music.aria.acquisition.live.SoulseekLiveSelectionTest com.dev.aria.test/androidx.test.runner.AndroidJUnitRunner >"$raw" 2>&1
rc=$?
set -e
printf 'case\tsearch\tdecision\treason\tobserved\teligible\trank_rejected\tpreflight_rejected\talbum_rejected\tquality_rejected\ttruncated\telapsed_ms\trank_detail\tpreflight_detail\talbum_detail\tquality_detail\tartist_credit_gaps\tmissing_title\tmissing_artist\ttie_resolution\ttie_groups\tv2_status\tv2_reason\tv2_relation\tv2_planned_probes\tv2_alternative_encode\tlossless_reason\tlossless_relation\tvariant_reason\tvariant_relation\tnormalized_reason\tnormalized_relation\tquarantine_reason\tquarantine_relation\tstandard_rate_reason\tstandard_rate_relation\n' > acquisition-live-report.tsv
awk -F= '/^INSTRUMENTATION_STATUS: aria_live=/{sub(/\r$/, "", $2); if ($2 ~ /^[A-Za-z0-9_\t,:-]+$/ && split($2,a,"\t")==36) print $2}' "$raw" >> acquisition-live-report.tsv
cat acquisition-live-report.tsv
printf 'case\tinitial_kind\tfallback_1_kind\tfallback_2_kind\ttickets\tbudget_skipped\tinitial_replies\tfallback_1_replies\tfallback_2_replies\tinitial_files\tfallback_1_files\tfallback_2_files\treachability\tdirect_accepted\tindirect_offers\tindirect_connected\traw_responses\tshadow_title_filtered\tadmitted\tunsupported_format\ttruncated_slots\tconnect_failed\tinit_failed\treply_failed\treply_timeout\treply_eof\treply_rejected\tserver_policy_notice\n' > acquisition-live-search.tsv
awk -F= '/^INSTRUMENTATION_STATUS: aria_search=/{sub(/\r$/, "", $2); if ($2 ~ /^[A-Za-z0-9_\t,:-]+$/ && split($2,a,"\t")==28) print $2}' "$raw" >> acquisition-live-search.tsv
cat acquisition-live-search.tsv
if [[ "$recovery" == true ]]; then
  printf 'case\tinitial_status\tfinal_status\treason\tplanned\tinspected\tcorroborated\tcontradictory\tselected_ordinal\tcohort_reason\tcohort_ordinal\n' > acquisition-live-recovery.tsv
  awk -F= '/^INSTRUMENTATION_STATUS: aria_recovery=/{sub(/\r$/, "", $2); if ($2 ~ /^[A-Za-z0-9_\t]+$/ && split($2,a,"\t")==11) print $2}' "$raw" >> acquisition-live-recovery.tsv
  cat acquisition-live-recovery.tsv
  printf 'case\tordinal\tinitial_identity\tinitial_quality\tinitial_conflicts\tinitial_unknown\tfinal_identity\tfinal_quality\tfinal_conflicts\tfinal_unknown\n' > acquisition-live-recovery-candidates.tsv
  awk -F= '/^INSTRUMENTATION_STATUS: aria_recovery_candidate=/{sub(/\r$/, "", $2); if ($2 ~ /^[A-Za-z0-9_\t,]+$/ && split($2,a,"\t")==10) print $2}' "$raw" >> acquisition-live-recovery-candidates.tsv
fi
# Only the structured candidate payload is exported; never raw logcat.
python3 - "$raw" "$names" <<'PY'
import base64, json, sys
from pathlib import Path
source, names = sys.argv[1:]
fields = {"case","candidate","selected","stage","reason","score","match","warnings","preflight","album","quality","album_shape","availability","format","duration","bitrate","sample_rate","bit_depth","tie_resolution","v2_selected","lossless_selected","variant_selected","normalized_selected","quarantine_selected","standard_rate_selected","label_diagnostic","v2_identity","v2_quality","v2_conflicts","v2_unknown"}
with open("acquisition-live-candidates.jsonl","w",encoding="utf-8") as out:
    for line in Path(source).read_text(errors="replace").splitlines():
        prefix="INSTRUMENTATION_STATUS: aria_candidate="
        if not line.startswith(prefix): continue
        obj=json.loads(base64.b64decode(line[len(prefix):],validate=True))
        if set(obj) != fields | ({"filename"} if names=="true" else set()):
            raise SystemExit("Unexpected candidate report schema")
        if "filename" in obj and ("/" in obj["filename"] or chr(92) in obj["filename"]):
            raise SystemExit("Candidate filename contains a path")
        out.write(json.dumps(obj,ensure_ascii=False)+"\n")
PY
# Check identity set, not merely row count. Duplicate/missing rows fail closed.
if [[ "$rc" != 0 ]] || ! grep -q 'OK (1 test)' "$raw" || ! python3 - "$cases" "$recovery" <<'PY'
import csv, sys, json, collections
with open("acquisition-live-report.tsv", newline="") as f:
    reports = list(csv.DictReader(f, delimiter="\t"))
    ids = [row["case"] for row in reports]
requested = sys.argv[1].split(",") if sys.argv[1] else None
with open("acquisition-live-search.tsv", newline="") as f:
    searches = list(csv.DictReader(f, delimiter="\t"))
    search_ids = [row["case"] for row in searches]
    assert all(row["server_policy_notice"] in {"NOT_RECEIVED","NO_OVERLAP","POSSIBLE_OVERLAP","MALFORMED"} for row in searches), "Invalid policy audit"
assert search_ids == ids, "Missing or misordered discovery audit"
assert len(ids) == len(set(ids)), "Duplicate report rows"
assert (ids == requested if requested else len(ids) == 30), "Incomplete or misordered corpus"
if sys.argv[2] == "true":
    with open("acquisition-live-recovery.tsv", newline="") as f:
        recovery_rows=list(csv.DictReader(f,delimiter="\t"))
    assert ids==["seventeen_very_nice"] and len(recovery_rows)==1
    recovery=recovery_rows[0]
    assert recovery["case"]==ids[0], "Unexpected recovery case"
    statuses={"PROVISIONAL","RECOVER_EVIDENCE","ABSTAIN","NOT_EVALUATED"}
    assert recovery["initial_status"] in statuses and recovery["final_status"] in statuses
    planned,inspected,corroborated,contradictory,ordinal=(
        int(recovery[k]) for k in ("planned","inspected","corroborated","contradictory","selected_ordinal"))
    assert 0<=inspected<=planned<=3 and 0<=corroborated<=3*inspected and 0<=contradictory<=9
    assert 0<=ordinal<=int(reports[0]["observed"])
    assert (ordinal>0)==(recovery["final_status"]=="PROVISIONAL")
    assert recovery["initial_status"]!="NOT_EVALUATED" or (recovery["final_status"]=="NOT_EVALUATED" and planned==0)
    assert recovery["final_status"]!="PROVISIONAL" or recovery["initial_status"]=="PROVISIONAL" or (
        inspected>0 and corroborated>0 and contradictory==0), "Unexpected positive recovery"
    with open("acquisition-live-recovery-candidates.tsv", newline="") as f:
        canonical=list(csv.DictReader(f,delimiter="\t"))
    assert len(canonical)==int(reports[0]["observed"]), "Canonical audit cardinality mismatch"
    assert [int(x["ordinal"]) for x in canonical]==list(range(1,len(canonical)+1))
    reasons={"INVALID_TARGET","INCOMPLETE_SAMPLE","TITLE","ARTIST","VERSION","RELEASE_CONTEXT",
             "EXACT_EDITION_UNPROVEN","DURATION","INVALID_SIZE","ENCODING","QUALITY",
             "AMBIGUOUS_CLAIMS","NO_READY_SOURCE","NO_ELIGIBLE_CANDIDATE"}
    for item in canonical:
        assert item["case"]==ids[0]
        for stage in ("initial","final"):
            identity,quality=(item[stage+"_identity"],item[stage+"_quality"])
            assert identity in {"ELIGIBLE","NEEDS_EVIDENCE","REJECTED","NOT_EVALUATED"}
            assert quality in {"ELIGIBLE","NEEDS_EVIDENCE","REJECTED","NOT_EVALUATED"}
            assert (identity=="NOT_EVALUATED")== (quality=="NOT_EVALUATED")
            for kind in ("conflicts","unknown"):
                value=item[stage+"_"+kind]
                assert value=="NONE" or (identity!="NOT_EVALUATED" and
                    set(value.split(","))<=reasons), "Unexpected canonical reason"
    cohort=int(recovery["cohort_ordinal"])
    cohort_reason=recovery["cohort_reason"]
    assert cohort_reason in {"NOT_EVALUATED","COMPATIBLE_DECLARATIONS","NOT_APPLICABLE",
        "IDENTITY_UNPROVEN","POSITION_CONFLICT","TECHNICAL_CONFLICT","NO_READY_SOURCE"}
    assert 0<=cohort<=len(canonical)
    assert (cohort>0)==(cohort_reason=="COMPATIBLE_DECLARATIONS")
    assert cohort_reason=="NOT_EVALUATED" or recovery["reason"]=="AMBIGUOUS_CLAIMS"
    if cohort:
        candidate=canonical[cohort-1]
        assert candidate["final_identity"]==candidate["final_quality"]=="ELIGIBLE"
        assert candidate["final_conflicts"]==candidate["final_unknown"]=="NONE"
    if ordinal:
        winner=canonical[ordinal-1]
        assert winner["final_identity"]==winner["final_quality"]=="ELIGIBLE"
        assert winner["final_conflicts"]==winner["final_unknown"]=="NONE"
# Reconcile per-candidate audit against the real coordinator's report.
# An instrumentation success alone must not hide missing candidate evidence.
groups = collections.defaultdict(list)
with open("acquisition-live-candidates.jsonl", encoding="utf-8") as f:
    for line in f:
        row = json.loads(line)
        assert row["case"] in ids, "Unexpected candidate case"
        groups[row["case"]].append(row)
for report in reports:
    group = groups[report["case"]]
    assert len(group) == int(report["observed"]), "Candidate report cardinality mismatch"
    assert sorted(x["candidate"] for x in group) == list(range(1, len(group)+1)), "Invalid candidate ordinals"
    assert sum(x["selected"] is True for x in group) == (report["decision"] == "SELECTED"), "Selected candidate missing or duplicated"
    assert report["v2_status"] in {"PROVISIONAL","RECOVER_EVIDENCE","ABSTAIN","NOT_EVALUATED"}, "Invalid shadow status"
    assert sum(x["v2_selected"] is True for x in group) == (report["v2_status"] == "PROVISIONAL"), "Shadow selection cardinality mismatch"
    v1_winner = next((x["candidate"] for x in group if x["selected"]), None)
    v2_winner = next((x["candidate"] for x in group if x["v2_selected"]), None)
    expected_relation = ("NOT_EVALUATED" if report["v2_status"] == "NOT_EVALUATED" else
        "BOTH_ABSTAIN" if v1_winner is None and v2_winner is None else
        "V2_ONLY" if v1_winner is None else "V1_ONLY" if v2_winner is None else
        "SAME_OFFER" if v1_winner == v2_winner else "DIFFERENT_OFFER")
    assert report["v2_relation"] == expected_relation, "Shadow comparison mismatch"
    for prefix in ("lossless","variant","normalized","quarantine","standard_rate"):
        lr = report[prefix + "_reason"]
        assert lr in {"NOT_EVALUATED","COMPATIBLE_DECLARATIONS","NOT_APPLICABLE",
                      "IDENTITY_UNPROVEN","POSITION_CONFLICT","TECHNICAL_CONFLICT","NO_READY_SOURCE"}, "Invalid audit reason"
        lw = [x["candidate"] for x in group if x[prefix + "_selected"] is True]
        assert len(lw) == (lr == "COMPATIBLE_DECLARATIONS"), "Audit cardinality mismatch"
        assert lr == "NOT_EVALUATED" or (report["v2_reason"] == "AMBIGUOUS_CLAIMS" and report["truncated"] == "0"), "Invalid audit evaluation scope"
        expected = ("NOT_EVALUATED" if lr == "NOT_EVALUATED" else
            "ABSTAINED" if not lw else "NEW_PROVISIONAL" if v1_winner is None else
            "SAME_V1_OFFER" if lw[0] == v1_winner else "DIFFERENT_V1_OFFER")
        assert report[prefix + "_relation"] == expected, "Audit comparison mismatch"
    diagnostics = {"NOT_EVALUATED","BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE",
                   "UNSAFE_LABEL","ARTIST_CONFLICT","TITLE_UNPROVEN","ARTIST_UNPROVEN","POSITION_OR_LABEL_UNPROVEN"}
    for item in group:
        d = item["label_diagnostic"]
        assert d in diagnostics, "Invalid label diagnostic"
        eligible = item["v2_identity"] == "ELIGIBLE" and item["v2_quality"] == "ELIGIBLE"
        expected = report["normalized_reason"] != "NOT_EVALUATED" and eligible
        assert (d != "NOT_EVALUATED") == expected, "Missing or out-of-scope label diagnostic"
        if item["normalized_selected"] or item["quarantine_selected"] or item["standard_rate_selected"]:
            assert d in {"BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE"}, "Selected label unresolved"
    if report["quarantine_reason"] == "COMPATIBLE_DECLARATIONS" and report["normalized_reason"] != "COMPATIBLE_DECLARATIONS":
        assert report["normalized_reason"] == "IDENTITY_UNPROVEN", "Quarantine bypassed a nonidentity stop"
        unresolved = [x for x in group if x["label_diagnostic"] not in
            {"NOT_EVALUATED","BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE"}]
        assert len(unresolved) == 1 and unresolved[0]["label_diagnostic"] == "ARTIST_UNPROVEN", "Invalid quarantine evidence"
        assert sum(x["label_diagnostic"] in {"BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE"} for x in group) >= 3, "Insufficient compatible offers"
        assert not unresolved[0]["quarantine_selected"], "Quarantined offer selected"
    if report["standard_rate_reason"] == "COMPATIBLE_DECLARATIONS":
        eligible_claims = [x for x in group if x["v2_identity"] == "ELIGIBLE" and x["v2_quality"] == "ELIGIBLE"]
        selected_rate = next(x for x in group if x["standard_rate_selected"])
        if report["quarantine_reason"] == "COMPATIBLE_DECLARATIONS":
            assert selected_rate["quarantine_selected"], "Standard rate changed a prior compatible selection"
        else:
            assert report["quarantine_reason"] == "TECHNICAL_CONFLICT", "Standard rate bypassed a nontechnical stop"
            rates = {x["sample_rate"] for x in eligible_claims}
            assert len(rates) == 2, "Expected two eligible sample rates"
            standard = rates & {44100,48000}
            high = rates & {88200,96000,176400,192000}
            assert len(standard) == len(high) == 1, "Unexpected sample-rate pair"
            assert selected_rate["sample_rate"] in standard, "Selected high-rate outlier"
            high_claims = [x for x in eligible_claims if x["sample_rate"] in high]
            assert len(high_claims) == 1, "Multiple high-rate offers"
            assert all(x["format"].lower() == "flac" for x in eligible_claims), "Unexpected mixed-rate format"
            assert high_claims[0]["bit_depth"] == 24, "Unexpected high-rate depth"
            assert high_claims[0]["label_diagnostic"] in {"BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE"}, "Unproven high-rate identity"
            assert len({x["duration"] for x in eligible_claims}) == 1, "Mixed-rate duration conflict"
            assert sum(x["sample_rate"] in standard and x["label_diagnostic"] in {"BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE"} for x in eligible_claims) >= 3, "Insufficient supported standard-rate offers"
            unknown = [x for x in eligible_claims if x["label_diagnostic"] not in {"BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE"}]
            assert len(unknown) <= 1 and all(x["label_diagnostic"] == "ARTIST_UNPROVEN" for x in unknown), "Unexpected unresolved mixed-rate identity"
    assert 0 <= int(report["v2_planned_probes"]) <= 3, "Invalid shadow probe budget"
    if report["reason"] not in {"INCOMPLETE_SAMPLE", "CONTRADICTORY_SOURCE", "INVALID_TARGET"}:
        stages = collections.Counter(x["stage"] for x in group)
        for stage, field in (("ELIGIBLE","eligible"), ("RANK_REJECTED","rank_rejected"),
                             ("PREFLIGHT_REJECTED","preflight_rejected"),
                             ("ALBUM_REJECTED","album_rejected"), ("QUALITY_REJECTED","quality_rejected")):
            assert stages[stage] == int(report[field]), "Candidate funnel mismatch"
PY
then
  echo 'Live calibration incomplete or failed; inspect aggregate report only.'
  exit 1
fi

# Distinguish completed no-reply cases from infrastructure/test failures.
if ! awk -F '\t' 'NR>1 && ($2=="FOUND" || $2=="SCREENED_OUT") { seen=1 } END { exit !seen }' acquisition-live-report.tsv; then
  echo 'NO_PEER_OBSERVATIONS: completed corpus without valid replies.'
  exit 2
fi

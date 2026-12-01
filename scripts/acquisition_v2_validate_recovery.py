"""Validate canonical recovery telemetry without any network or audio access.

A folder probe can resolve release context only. Preserve the original
decision and independently reported cohort suggestion.
"""
import csv
from pathlib import Path


def validate(ids, observed, recovery_rows, canonical):
    assert 0 <= observed <= 512
    assert ids==["seventeen_very_nice"] and len(recovery_rows)==1
    recovery=recovery_rows[0]
    assert recovery["case"]==ids[0], "Unexpected recovery case"
    statuses={"PROVISIONAL","RECOVER_EVIDENCE","ABSTAIN","NOT_EVALUATED"}
    assert recovery["initial_status"] in statuses and recovery["final_status"] in statuses
    planned,inspected,corroborated,contradictory,ordinal=(
        int(recovery[k]) for k in ("planned","inspected","corroborated","contradictory","selected_ordinal"))
    assert 0<=inspected<=planned<=3 and 0<=corroborated<=3*inspected and 0<=contradictory<=9
    assert 0<=ordinal<=observed
    assert (ordinal>0)==(recovery["final_status"]=="PROVISIONAL")
    assert recovery["initial_status"]!="NOT_EVALUATED" or (recovery["final_status"]=="NOT_EVALUATED" and planned==0)
    if recovery["final_status"]=="PROVISIONAL":
        assert contradictory==0, "Contradictory positive recovery"
        if recovery["initial_status"]=="PROVISIONAL":
            assert not any((planned,inspected,corroborated)), "Unexpected recovery of an existing selection"
        else:
            assert recovery["initial_status"]=="RECOVER_EVIDENCE" and (
                inspected==planned and inspected>0 and corroborated>0), "Unexpected positive recovery"
    assert len(canonical)==observed, "Canonical audit cardinality mismatch"
    assert [int(x["ordinal"]) for x in canonical]==list(range(1,len(canonical)+1))
    reasons={"INVALID_TARGET","INCOMPLETE_SAMPLE","TITLE","ARTIST","VERSION","RELEASE_CONTEXT",
             "EXACT_EDITION_UNPROVEN","DURATION","INVALID_SIZE","ENCODING","QUALITY",
             "AMBIGUOUS_CLAIMS","NO_READY_SOURCE","NO_ELIGIBLE_CANDIDATE"}
    assessment_reasons={"TITLE","ARTIST","VERSION","RELEASE_CONTEXT",
        "EXACT_EDITION_UNPROVEN","DURATION","INVALID_SIZE","ENCODING","QUALITY"}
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
                    set(value.split(","))<=assessment_reasons and
                    len(value.split(","))==len(set(value.split(",")))), "Unexpected canonical reason"
            if identity!="NOT_EVALUATED":
                conflicts=set() if item[stage+"_conflicts"]=="NONE" else set(item[stage+"_conflicts"].split(","))
                unknown=set() if item[stage+"_unknown"]=="NONE" else set(item[stage+"_unknown"].split(","))
                assert not conflicts & unknown, "Conflicting evidence disposition"
                expected_identity=("REJECTED" if conflicts-{"QUALITY"} else
                    "NEEDS_EVIDENCE" if unknown-{"QUALITY"} else "ELIGIBLE")
                expected_quality=("REJECTED" if "QUALITY" in conflicts else
                    "NEEDS_EVIDENCE" if "QUALITY" in unknown else "ELIGIBLE")
                assert identity==expected_identity and quality==expected_quality, "Inconsistent assessment disposition"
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
    assert recovery["reason"] in reasons | {"NONE"}, "Unknown recovery reason"
    assert (recovery["reason"] == "NONE") == (
        recovery["final_status"] in {"PROVISIONAL", "NOT_EVALUATED"}), "Invalid decision reason"
    for stage in ("initial", "final"):
        evaluated = [row for row in canonical if row[stage+"_identity"] != "NOT_EVALUATED"]
        assert len(evaluated) in {0, observed}, "Partial canonical assessments"
        if recovery[stage+"_status"] in {"PROVISIONAL", "RECOVER_EVIDENCE"}:
            assert len(evaluated) == observed and observed > 0, "Missing required assessments"
        if recovery[stage+"_status"] == "NOT_EVALUATED":
            assert not evaluated, "Unexpected assessments"
    def reason_set(value):
        return set() if value == "NONE" else set(value.split(","))
    changes = 0
    for row in canonical:
        if row["final_identity"] == "NOT_EVALUATED":
            continue  # A blocked round may discard its final assessments.
        assert row["initial_identity"] != "NOT_EVALUATED", "Invented assessment"
        assert row["initial_quality"] == row["final_quality"], "Context changed quality"
        assert row["initial_conflicts"] == row["final_conflicts"], "Context changed conflicts"
        before = reason_set(row["initial_unknown"])
        after = reason_set(row["final_unknown"])
        assert after <= before and before-after <= {"RELEASE_CONTEXT"}, "Context changed unrelated evidence"
        if before != after:
            changes += 1
        else:
            assert row["initial_identity"] == row["final_identity"], "Unexplained identity change"
    assert changes == corroborated, "Corroboration count mismatch"
    if recovery["initial_status"] == "NOT_EVALUATED":
        assert recovery["reason"] == "NONE" and not any((planned, inspected, corroborated,
            contradictory, ordinal, cohort)), "Unexpected unevaluated recovery"
    if cohort:
        assert recovery["final_status"] == "ABSTAIN" and not ordinal
        assert contradictory == 0, "Contradictory cohort report"
        eligible = sum(row["final_identity"] == row["final_quality"] == "ELIGIBLE"
            and row["final_conflicts"] == row["final_unknown"] == "NONE" for row in canonical)
        assert eligible >= 2, "Cohort requires multiple eligible declarations"
    return {"observed": observed, "context_changes": changes, "cohort_ordinal": cohort}


def validate_files(ids, observed, root=Path(".")):
    def read(name):
        with (root / name).open(newline="", encoding="utf-8") as stream:
            return list(csv.DictReader(stream, delimiter="\t"))
    return validate(ids, observed, read("acquisition-live-recovery.tsv"),
                    read("acquisition-live-recovery-candidates.tsv"))

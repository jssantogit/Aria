import csv
import json
import tempfile
import unittest
from pathlib import Path
from acquisition_v2_summarize_live import aggregate

class SummaryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.path = self.root / "kpop1"
        self.path.mkdir()
        (self.root / "run-status.tsv").write_text(
            "corpus\texit_code\tstatus\nkpop1\t0\tOBSERVED\n")
    def write(self, rows, lossless=False, variants=False, normalized=False, quarantine=False, standard_rate=False):
        fields = ["case","search","decision","observed","truncated","v2_status",
                  "v2_reason","v2_relation","v2_planned_probes"]
        if lossless:
            fields += ["lossless_reason","lossless_relation"]
        if variants:
            fields += ["variant_reason","variant_relation"]
        if normalized:
            fields += ["normalized_reason","normalized_relation"]
        if quarantine:
            fields += ["quarantine_reason","quarantine_relation"]
        if standard_rate:
            fields += ["standard_rate_reason","standard_rate_relation"]
        with (self.path/"acquisition-live-report.tsv").open("w",newline="") as f:
            writer=csv.writer(f,delimiter="\t")
            writer.writerow(fields)
            writer.writerows(rows)
    def test_discovery_not_selection_failure(self):
        self.write([
            ["a","NO_REPLY","ABSTAINED",0,0,"ABSTAIN","NO_ELIGIBLE_CANDIDATE","BOTH_ABSTAIN",0],
            ["b","FOUND","ABSTAINED",4,0,"PROVISIONAL","NONE","V2_ONLY",0],
            ["c","FOUND","SELECTED",3,0,"RECOVER_EVIDENCE","NO_ELIGIBLE_CANDIDATE","V1_ONLY",1],
            ["d","FOUND","ABSTAINED",512,1,"ABSTAIN","INCOMPLETE_SAMPLE","BOTH_ABSTAIN",0],
        ])
        report=aggregate(self.root)
        self.assertEqual("NOT_INDEPENDENTLY_JUDGED",report["correctness"])
        self.assertEqual({"NO_RETAINED_OFFERS":1,"V2_ONLY":1,"V1_ONLY":1,"TRUNCATED":1},
                         report["all"]["comparison"])
        self.assertEqual(1,report["all"]["v2_provisional"])
        self.assertEqual(1,report["all"]["planned_probes"])
    def test_lossless_comparison_is_separate_from_baseline(self):
        self.write([
            ["a","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "COMPATIBLE_DECLARATIONS","SAME_V1_OFFER"],
            ["b","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "TECHNICAL_CONFLICT","ABSTAINED"],
        ],lossless=True)
        report=aggregate(self.root)["all"]
        self.assertEqual(0,report["v2_provisional"])
        self.assertEqual(1,report["lossless_additional_provisional"])
        self.assertEqual({"SAME_V1_OFFER":1,"ABSTAINED":1},report["lossless_comparison"])
    def test_variant_counts_never_double_count_a_narrow_success(self):
        self.write([
            ["a","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "COMPATIBLE_DECLARATIONS","SAME_V1_OFFER","COMPATIBLE_DECLARATIONS","SAME_V1_OFFER"],
            ["b","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "TECHNICAL_CONFLICT","ABSTAINED","COMPATIBLE_DECLARATIONS","DIFFERENT_V1_OFFER"],
            ["c","FOUND","SELECTED",1,0,"PROVISIONAL","NONE","SAME_OFFER",0,
             "NOT_EVALUATED","NOT_EVALUATED","NOT_EVALUATED","NOT_EVALUATED"],
        ],lossless=True,variants=True)
        report=aggregate(self.root)["all"]
        self.assertEqual(1,report["v2_provisional"])
        self.assertEqual(1,report["lossless_additional_provisional"])
        self.assertEqual(2,report["variant_additional_provisional"])
        self.assertEqual(3,report["variant_combined_provisional"])
    def test_normalized_result_keeps_prior_experiments_separate(self):
        self.write([
            ["a","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "TECHNICAL_CONFLICT","ABSTAINED","IDENTITY_UNPROVEN","ABSTAINED",
             "COMPATIBLE_DECLARATIONS","DIFFERENT_V1_OFFER"]
        ],lossless=True,variants=True,normalized=True)
        self.candidate_audit("a",["BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE",
                                  "NOT_EVALUATED","NOT_EVALUATED"])
        result=aggregate(self.root)
        report=result["all"]
        self.assertEqual({"BASELINE_COMPATIBLE":1,"NORMALIZED_COMPATIBLE":1,"NOT_EVALUATED":2},
                         result["label_diagnostics_by_case"]["a"]["label_counts"])
        self.assertEqual(2,result["label_diagnostics_by_case"]["a"]["evaluated"])
        self.assertEqual(0,report["variant_combined_provisional"])
        self.assertEqual(1,report["normalized_combined_provisional"])
    def candidate_audit(self, case, diagnostics):
        with (self.path/"acquisition-live-candidates.jsonl").open("w",encoding="utf-8") as f:
            for i,d in enumerate(diagnostics,1):
                f.write(json.dumps({"case":case,"candidate":i,"label_diagnostic":d,
                    "v2_identity":"ELIGIBLE" if d!="NOT_EVALUATED" else "NEEDS_EVIDENCE",
                    "v2_quality":"ELIGIBLE","filename":"not exported"})+"\n")
    def test_missing_or_invalid_diagnostics_fail_closed(self):
        self.write([
            ["a","FOUND","SELECTED",2,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "TECHNICAL_CONFLICT","ABSTAINED","IDENTITY_UNPROVEN","ABSTAINED",
             "IDENTITY_UNPROVEN","ABSTAINED"]
        ],lossless=True,variants=True,normalized=True)
        self.candidate_audit("a",["TITLE_UNPROVEN"])
        with self.assertRaises(ValueError):
            aggregate(self.root)
        self.candidate_audit("a",["TITLE_UNPROVEN","UNRECOGNIZED"])
        with self.assertRaises(ValueError):
            aggregate(self.root)
        self.candidate_audit("a",["TITLE_UNPROVEN","ARTIST_UNPROVEN"])
        result=aggregate(self.root)
        self.assertNotIn("not exported",json.dumps(result))
        self.assertEqual(2,result["label_diagnostics_by_case"]["a"]["evaluated"])
    def test_quarantine_increment_is_not_double_counted(self):
        self.write([
            ["a","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "TECHNICAL_CONFLICT","ABSTAINED","IDENTITY_UNPROVEN","ABSTAINED",
             "IDENTITY_UNPROVEN","ABSTAINED","COMPATIBLE_DECLARATIONS","DIFFERENT_V1_OFFER"]
        ],lossless=True,variants=True,normalized=True,quarantine=True)
        self.candidate_audit("a",["BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE",
                                  "BASELINE_COMPATIBLE","ARTIST_UNPROVEN"])
        report=aggregate(self.root)["all"]
        self.assertEqual(0,report["normalized_combined_provisional"])
        self.assertEqual(1,report["quarantine_combined_provisional"])
        self.assertEqual(1,report["quarantine_increment_over_normalized"])
    def test_standard_rate_increment_is_separate_from_quarantine(self):
        self.write([
            ["a","FOUND","SELECTED",4,0,"ABSTAIN","AMBIGUOUS_CLAIMS","V1_ONLY",0,
             "TECHNICAL_CONFLICT","ABSTAINED","TECHNICAL_CONFLICT","ABSTAINED",
             "TECHNICAL_CONFLICT","ABSTAINED","TECHNICAL_CONFLICT","ABSTAINED",
             "COMPATIBLE_DECLARATIONS","DIFFERENT_V1_OFFER"]
        ],lossless=True,variants=True,normalized=True,quarantine=True,standard_rate=True)
        self.candidate_audit("a",["BASELINE_COMPATIBLE","NORMALIZED_COMPATIBLE",
                                  "BASELINE_COMPATIBLE","BASELINE_COMPATIBLE"])
        report=aggregate(self.root)["all"]
        self.assertEqual(0,report["quarantine_combined_provisional"])
        self.assertEqual(1,report["standard_rate_combined_provisional"])
        self.assertEqual(1,report["standard_rate_increment_over_quarantine"])
    def test_duplicate_or_failed_run_rejected(self):
        row=["a","FOUND","SELECTED",1,0,"PROVISIONAL","NONE","SAME_OFFER",0]
        self.write([row,row])
        with self.assertRaises(ValueError):
            aggregate(self.root)
        self.write([row])
        (self.root/"run-status.tsv").write_text("corpus\texit_code\tstatus\nkpop1\t1\tFAILED\n")
        with self.assertRaises(ValueError):
            aggregate(self.root)

if __name__=="__main__":
    unittest.main()

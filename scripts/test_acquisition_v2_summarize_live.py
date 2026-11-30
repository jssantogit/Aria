import csv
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
    def write(self, rows, lossless=False):
        fields = ["case","search","decision","observed","truncated","v2_status",
                  "v2_reason","v2_relation","v2_planned_probes"]
        if lossless:
            fields += ["lossless_reason","lossless_relation"]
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

import copy
import tempfile
import unittest
from pathlib import Path
from catalog_recording_tag_global_comparison import TAGS, ARMS, benchmark, read_samples, compare

def global_report():
    return {"scope":"complete_fixed_corpus_recording_tag_join_to_core_snapshot","target":12,
            "snapshot":"fixture","scenarios":[{"tag":t,"eligible_positive":20,"eligible_two_or_more":20,
                "cutoff_12":3,"strictly_above_cutoff":5,"tied_at_cutoff":15} for t in TAGS],
            "histogram":[{"tag_name":t,"eligibility":"eligible_official_nonvideo",
                "net_votes":v,"recording_tag_rows":n} for t in TAGS for v,n in ((5,5),(3,15))]}

def sample():
    return {"status":"observed","error":"none","invariant":"true","selected":12,"raw":50,
            "eligible":25,"ranked_votes":28,"baseline_votes":18,"cutoff":2,"ranked_artists":9}

def line(t,a,b):
    d={"tag":t,"arm":a,"budget":b,"status":"observed","error":"none","pages":1,
       "raw":50,"total":100,"decoded":48,"unique":45,"exact":40,"eligible":25,"selected":12,
       "baseline_votes":18,"ranked_votes":28,"ranked_multi":12,"ranked_artists":9,
       "baseline_artists":8,"cutoff":2,"invariant":"true"}
    return "MB_DEPTH|"+"|".join(f"{k}={v}" for k,v in d.items())

class ComparisonTest(unittest.TestCase):
    def test_global_tied_cutoff(self):
        b=benchmark(global_report())[TAGS[0]]
        self.assertEqual(46,b["global_top12_votes"])
        self.assertEqual(3,b["global_cutoff"])
        self.assertEqual(15,b["global_tied_at_cutoff"])

    def test_mismatched_global_tier_rejected(self):
        g=global_report()
        g["histogram"][0]["recording_tag_rows"]+=1
        with self.assertRaisesRegex(ValueError,"accounting"):
            benchmark(g)

    def test_mismatched_global_cutoff_rejected(self):
        g=global_report()
        g["scenarios"][0]["cutoff_12"]=4
        with self.assertRaisesRegex(ValueError,"cutoff"):
            benchmark(g)

    def test_sample_gap_not_identity_recall(self):
        r=compare(global_report(),{(TAGS[0],"standard",100):sample()})
        self.assertEqual("aggregate_vote_strength_comparison_not_identity_recall",r["scope"])
        self.assertEqual(18,r["scenarios"][0]["vote_sum_gap"])

    def test_partial_not_comparable(self):
        s=sample();s["status"]="partial"
        row=compare(global_report(),{(TAGS[0],"standard",100):s})["scenarios"][0]
        self.assertIsNone(row["vote_sum_gap"])
        self.assertEqual("not_comparable",row["status"])

    def test_live_exceeds_snapshot_not_clamped(self):
        s=sample();s["ranked_votes"]=50
        row=compare(global_report(),{(TAGS[0],"standard",100):s})["scenarios"][0]
        self.assertEqual(-4,row["vote_sum_gap"])
        self.assertTrue(row["sample_exceeds_snapshot"])

    def test_sample_grid_and_duplicates(self):
        lines=[line(t,a,b) for t in TAGS for a,budgets in ARMS.items() for b in budgets]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines))
            self.assertEqual(72,len(read_samples(path)))
            path.write_text("\n".join(lines+[lines[0]]))
            with self.assertRaisesRegex(ValueError,"duplicate"):
                read_samples(path)
            path.write_text("\n".join(lines[:-1]))
            with self.assertRaisesRegex(ValueError,"incomplete"):
                read_samples(path)

    def test_accounting_rejection(self):
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text(line(TAGS[0],"standard",50).replace("eligible=25","eligible=41"))
            with self.assertRaisesRegex(ValueError,"accounting"):
                read_samples(path)

if __name__ == "__main__":
    unittest.main()

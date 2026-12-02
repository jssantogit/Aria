import tempfile
import unittest
from pathlib import Path
from catalog_recording_tag_global_comparison import TAGS, ARMS, benchmark, read_samples, read_unions, read_offsets, compare

def global_report():
    return {"scope":"complete_fixed_corpus_recording_tag_join_to_core_snapshot","target":12,
            "snapshot":"fixture","scenarios":[{"tag":t,"eligible_positive":20,"eligible_two_or_more":20,
                "cutoff_12":3,"strictly_above_cutoff":5,"tied_at_cutoff":15} for t in TAGS],
            "histogram":[{"tag_name":t,"eligibility":"eligible_official_nonvideo",
                "net_votes":v,"recording_tag_rows":n} for t in TAGS for v,n in ((5,5),(3,15))]}

def sample():
    return {"status":"observed","error":"none","invariant":"true","selected":12,"raw":50,
            "eligible":25,"ranked_votes":28,"baseline_votes":18,"cutoff":2,"ranked_artists":9}

def sample_line(t,a,b):
    d={"tag":t,"arm":a,"budget":b,"status":"observed","error":"none","pages":1,
       "raw":50,"total":100,"decoded":48,"unique":45,"exact":40,"eligible":25,"selected":12,
       "baseline_votes":18,"ranked_votes":28,"ranked_multi":12,"ranked_artists":9,
       "baseline_artists":8,"cutoff":2,"invariant":"true",
       "diverse_votes":27,"diverse_multi":11,"diverse_artists":14,"diverse_max_artist_count":2,
       "diverse_cutoff":2,"diverse_invariant":"true",
       "lead_diverse_votes":26,"lead_diverse_artists":10,"lead_diverse_max_artist_count":2,
       "lead_diverse_invariant":"true"}
    return "MB_DEPTH|"+"|".join(f"{k}={v}" for k,v in d.items())

def union_line(t):
    d={"tag":t,"status":"observed","standard_pages":6,"filtered_pages":2,
       "standard_raw":300,"filtered_raw":100,"combined_raw":400,"combined_decoded":380,
       "merged_unique":350,"conflicts":2,"standard_error":"none","filtered_error":"none",
       "eligible":300,"selected":12,"standard_votes":30,"filtered_votes":22,"union_votes":34,
       "union_artists":9,"union_max_artist_count":3,"diverse_votes":32,"diverse_artists":14,
       "diverse_max_artist_count":2,"lead_diverse_votes":31,"lead_diverse_artists":11,
       "lead_diverse_max_artist_count":2,"lead_diverse_invariant":"true",
       "vote_gain_vs_standard":4,"artist_gain_vs_standard":2,"invariant":"true"}
    return "MB_DEPTH_UNION|"+"|".join(f"{k}={v}" for k,v in d.items())


def offset_line(t,o):
    d={"tag":t,"offset":o,"status":"observed","error":"none","total":5000,"raw":50,
       "decoded":48,"eligible":40,"selected":12,"votes":30,"multi":8,
       "lead_artists":10,"max_lead_artist_count":2,"invariant":"true"}
    return "MB_DEPTH_OFFSET|"+"|".join(f"{k}={v}" for k,v in d.items())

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

    def test_sample_gap_not_identity_recall_and_license_is_explicit(self):
        r=compare(global_report(),{(TAGS[0],"standard",100):sample()})
        self.assertEqual("aggregate_vote_strength_comparison_not_identity_recall",r["scope"])
        self.assertEqual(18,r["scenarios"][0]["vote_sum_gap"])
        self.assertEqual("CC BY-NC-SA 3.0",r["report_license"])
        self.assertIn("creativecommons.org",r["report_license_url"])
        self.assertIn("Filtered to",r["modifications"])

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

    def test_sample_grid_ignores_union_and_summary_rows(self):
        lines=[sample_line(t,a,b) for t in TAGS for a,budgets in ARMS.items() for b in budgets]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines+[union_line(TAGS[0]),"MB_DEPTH_SUMMARY|complete=72|partial=0|invalid=0|union_complete=12|union_partial=0|union_invalid=0"]))
            self.assertEqual(72,len(read_samples(path)))
            path.write_text("\n".join(lines+[lines[0]]))
            with self.assertRaisesRegex(ValueError,"duplicate"):
                read_samples(path)
            path.write_text("\n".join(lines[:-1]))
            with self.assertRaisesRegex(ValueError,"incomplete"):
                read_samples(path)

    def test_union_grid_and_comparison(self):
        lines=[union_line(t) for t in TAGS]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines))
            unions=read_unions(path)
            self.assertEqual(12,len(unions))
            r=compare(global_report(),{(TAGS[0],"standard",100):sample()},unions)
            union=next(x for x in r["scenarios"] if x["arm"]=="standard_plus_audio_filter_union")
            self.assertEqual(12,union["selected"])
            self.assertEqual(12,union["sample_votes"]-22)  # 34 union votes vs fixture's 22 baseline
            self.assertEqual(12,union["vote_sum_gap"])

    def test_union_partial_is_not_comparable(self):
        u={t:{"status":"partial","selected":12,"invariant":"true","union_votes":30,
              "union_artists":9,"lead_diverse_votes":29,"lead_diverse_artists":10,
              "diverse_votes":28,"diverse_artists":12,"standard_raw":300,"filtered_raw":100,
              "combined_raw":400,"eligible":20,"conflicts":0,"vote_gain_vs_standard":0,
              "artist_gain_vs_standard":0} for t in TAGS}
        row=compare(global_report(),{},u)["scenarios"][0]
        self.assertIsNone(row["vote_sum_gap"])
        self.assertEqual("not_comparable",row["status"])

    def test_deep_offset_grid_and_comparison(self):
        lines=[offset_line(tag,offset) for tag in TAGS for offset in (500,1000,2000,5000,10000)]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines))
            offsets=read_offsets(path)
            self.assertEqual(60,len(offsets))
            report=compare(global_report(),{},offsets=offsets)
            self.assertEqual(60,len(report["scenarios"]))
            self.assertEqual(16,report["scenarios"][0]["vote_sum_gap"])

    def test_offset_partial_not_comparable(self):
        lines=[offset_line(tag,offset) for tag in TAGS for offset in (500,1000,2000,5000,10000)]
        lines[0]=lines[0].replace("status=observed","status=partial")
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines))
            offsets=read_offsets(path)
            row=compare(global_report(),{},offsets=offsets)["scenarios"][0]
            self.assertEqual("not_comparable",row["status"])
            self.assertIsNone(row["vote_sum_gap"])

    def test_offset_300_extended_schema_and_vote_preservation(self):
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            lines=[offset_line(tag,300)+"|lead_tie_votes=30|lead_tie_artists=10|lead_tie_invariant=true" for tag in TAGS]
            path.write_text("\n".join(lines))
            self.assertEqual(12,len(read_offsets(path)))
            path.write_text("\n".join(lines[:-1]))
            with self.assertRaisesRegex(ValueError,"incomplete"):
                read_offsets(path)
            path.write_text("\n".join(lines).replace("lead_tie_votes=30","lead_tie_votes=29",1))
            with self.assertRaisesRegex(ValueError,"lead tie"):
                read_offsets(path)

    def test_latest_depth_extension_must_preserve_votes(self):
        lines=[sample_line(t,a,b)+"|identical_duplicate_groups=0|duplicate_conflicts=0|ranked_lead_artists=9|ranked_max_lead_artist_count=3|lead_tie_votes=28|lead_tie_artists=10|lead_tie_max_artist_count=2|lead_tie_invariant=true" for t in TAGS for a,budgets in ARMS.items() for b in budgets]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines))
            self.assertEqual(72,len(read_samples(path)))
            path.write_text("\n".join(lines).replace("lead_tie_votes=28","lead_tie_votes=27",1))
            with self.assertRaisesRegex(ValueError,"lead tie"):
                read_samples(path)

    def test_latest_union_extension(self):
        lines=[union_line(t)+"|identical_duplicate_groups=20|union_ranked_lead_artists=9|union_ranked_max_lead_artist_count=3|lead_tie_votes=34|lead_tie_artists=10|lead_tie_max_artist_count=2|lead_tie_invariant=true|lead_vote_gain_vs_standard_lead=4|lead_artist_gain_vs_standard_lead=1" for t in TAGS]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text("\n".join(lines))
            self.assertEqual(12,len(read_unions(path)))
            path.write_text("\n".join(lines).replace("lead_tie_votes=34","lead_tie_votes=33",1))
            with self.assertRaisesRegex(ValueError,"lead tie"):
                read_unions(path)

    def test_accounting_rejection(self):
        lines=[sample_line(t,a,b) for t in TAGS for a,budgets in ARMS.items() for b in budgets]
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"sample.txt"
            path.write_text(lines[0].replace("eligible=25","eligible=41"))
            with self.assertRaisesRegex(ValueError,"accounting"):
                read_samples(path)

if __name__ == "__main__":
    unittest.main()

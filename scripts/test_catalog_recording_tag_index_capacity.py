import unittest
from catalog_recording_tag_index_capacity import TAGS, tier_plan, audit

def fixture():
    return {"scope":"complete_fixed_corpus_recording_tag_join_to_core_snapshot","snapshot":"fixture",
        "target":12,"scenarios":[{"tag":t,"eligible_positive":25,"eligible_two_or_more":25,
            "cutoff_12":3,"strictly_above_cutoff":5,"tied_at_cutoff":20} for t in TAGS],
        "histogram":[{"tag_name":t,"eligibility":"eligible_official_nonvideo",
            "net_votes":v,"recording_tag_rows":n} for t in TAGS for v,n in ((5,5),(3,20))]}

class IndexCapacityTest(unittest.TestCase):
    def test_complete_cutoff_tier(self):
        p=tier_plan({5:5,3:20,1:1000},12,32)
        self.assertEqual(25,p["complete_tier_candidates"])
        self.assertEqual(5,p["strictly_above_cutoff"])
        self.assertEqual("fits",p["status"])

    def test_overflow_never_truncates_ties(self):
        p=tier_plan({5:5,3:300},12,128)
        self.assertEqual(305,p["complete_tier_candidates"])
        self.assertEqual("tie_overflow",p["status"])
        self.assertTrue(p["requires_arbitrary_truncation"])

    def test_underfilled(self):
        p=tier_plan({3:2},12,128)
        self.assertEqual("underfilled",p["status"])
        self.assertIsNone(p["cutoff_votes"])

    def test_exact_boundary(self):
        p=tier_plan({5:5,3:7,1:100},12,12)
        self.assertEqual(12,p["complete_tier_candidates"])
        self.assertEqual("fits",p["status"])

    def test_fixed_corpus_and_size(self):
        r=audit(fixture())
        self.assertEqual(192,len(r["scenarios"]))
        s=r["summary"][0]
        self.assertEqual(12,s["fits"])
        self.assertEqual(300,s["complete_tier_candidate_associations"])
        self.assertEqual(10800,s["minimal_fixed_fields_bytes_estimate"])

    def test_duplicate_tiers_rejected(self):
        g=fixture()
        g["histogram"].append(g["histogram"][0])
        with self.assertRaisesRegex(ValueError,"duplicate"):
            audit(g)

    def test_inconsistent_global_cutoff_rejected(self):
        g=fixture()
        g["scenarios"][0]["cutoff_12"]=2
        with self.assertRaisesRegex(ValueError,"cutoff"):
            audit(g)

if __name__=="__main__":
    unittest.main()

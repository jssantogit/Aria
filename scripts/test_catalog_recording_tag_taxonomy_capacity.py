import tempfile
import unittest
from pathlib import Path
from test_catalog_recording_tag_global_eligibility import GlobalEligibilityTest, archive
from catalog_recording_tag_taxonomy_capacity import audit, taxonomy, copy_name, check_controls, TAGS

def genre(n,name):
    return [str(n),"00000000-0000-4000-8000-"+str(n).zfill(12),name,"","0",""]

class TaxonomyCapacityTest(unittest.TestCase):
    def fixture(self,root):
        derived,core,tables=GlobalEligibilityTest().fixture(root)
        tables["genre"]=[genre(1,"Jazz Fusion"),genre(2,"Genre Without Tags"),genre(3,"No Recordings")]
        archive(core,tables)
        archive(derived,{"tag":[["1","jazz fusion",""],["2","jazz fusion rock",""],["3","no recordings",""]],
            "recording_tag":[["1","1","3",""],["2","1","2",""],["3","1","4",""],["4","1","1",""],
                ["5","1","-1",""],["7","1","5",""],["8","1","2",""],["6","2","99",""]]})
        return derived,core,tables

    def test_full_taxonomy_preserves_absent_and_empty_distinction(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            derived,core,_=self.fixture(root)
            query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            result=audit(core,derived,root/"scratch.sqlite",query,"fixture")
            self.assertEqual(3,result["official_genres"])
            rows={r["tag"]:r for r in result["scenarios"]}
            self.assertEqual("tag_absent",rows["genre without tags"]["status"])
            self.assertEqual("no_recording_tags",rows["no recordings"]["status"])
            self.assertEqual((6,2,1),tuple(rows["jazz fusion"][k] for k in ("positive","eligible_positive","eligible_two_or_more")))
            self.assertNotIn("jazz fusion rock",rows)
            self.assertEqual(48,len(result["capacity"]))
            self.assertEqual(3,result["summary"][0]["underfilled"])
            self.assertFalse(result["fixed_corpus_control_verified"])

    def test_ambiguous_normalized_genres_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);_,core,tables=self.fixture(root)
            tables["genre"].append(genre(4,"JAZZ FUSION"))
            archive(core,tables)
            with self.assertRaisesRegex(ValueError,"ambiguous"):
                taxonomy(core)

    def test_copy_names_and_exact_spelling(self):
        self.assertEqual("a\\b",copy_name(b"a\\\\b"))
        self.assertEqual("é",copy_name(b"\\xc3\\xa9"))
        with self.assertRaisesRegex(ValueError,"invalid"):
            copy_name(b"a\\tb")

    def test_control_snapshot_and_counts(self):
        rows=[{"tag":t,"positive":6,"eligible_positive":2,"eligible_two_or_more":1,
               "cutoff_12":None,"strictly_above_cutoff":None,"tied_at_cutoff":None} for t in TAGS]
        reference={"scope":"complete_fixed_corpus_recording_tag_join_to_core_snapshot","snapshot":"fixture","scenarios":rows}
        check_controls(rows,reference,"fixture")
        with self.assertRaisesRegex(ValueError,"snapshot"):
            check_controls(rows,reference,"other")
        altered=[dict(r) for r in rows];altered[0]["eligible_positive"]=1
        with self.assertRaisesRegex(ValueError,"control mismatch"):
            check_controls(altered,reference,"fixture")

if __name__=="__main__":
    unittest.main()

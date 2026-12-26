import json,sqlite3,unittest
from aria_index_acousticbrainz_full import rollup_archive,iterrows,merge_rows,stats_row
from aria_index_acoustic_sources import AB_SCHEMA
from collections import Counter
class FullRollupTest(unittest.TestCase):
    def test_merged_model_disagreement_and_duplicate_ordinals(self):
        def make(ordinal,label,p):
            raw=sqlite3.connect(":memory:");raw.executescript(AB_SCHEMA)
            models=json.dumps({"genre_dortmund":{"label":label,"p":p}})
            raw.execute("INSERT INTO ab_model_evidence VALUES(?,?,?,?)",(b"x"*16,ordinal,models,'{"extractor":"2.0"}'))
            result=sqlite3.connect(":memory:");rollup_archive(raw,result)
            return next(iterrows(result))
        a=make(0,"metal",0.91);b=make(1,"rock",0.72)
        v=merge_rows([a,b]);self.assertEqual(json.loads(v[1]),[0,1])
        self.assertEqual(json.loads(v[4])["genre_dortmund"],{"metal":[1,910000,910000,910000],"rock":[1,720000,720000,720000]})
        counts=Counter();stats_row(counts,v)
        self.assertEqual(counts["recordings_with_model_disagreement"],1)
        self.assertEqual(counts["submissions"],2)
        with self.assertRaises(ValueError):merge_rows([a,a])

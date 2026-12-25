import gzip
import json
import tempfile
import unittest
from pathlib import Path
from aria_index_specialist_census_overlap import scan, file_sha256

def gid(i): return f"00000000-0000-4000-8000-{i:012d}"

class CensusOverlapTest(unittest.TestCase):
    def test_scope_counts_and_prior_collision(self):
        reg=json.loads(Path("docs/research/aria-specialist-source-registry.json").read_text())
        rows=[]
        for source,entity,i,ext in [("metal_archives","artist",1,"1"),("metal_archives","artist",1,"1"),
                 ("metal_archives","artist",2,"2"),("the_session","work",5,None),("vocadb","recording",6,"6")]:
            rows.append(dict(source=source,entity=entity,mbid=gid(i),external_id=ext,
                             url_sha256=f"{len(rows)+1:064x}",relationship="other databases",evidence="mb_core_equivalence_link"))
        prior={"nodes":[{"mbid":gid(i),"edges":[{"mbid":gid(i),"source":s,"source_id":v,"status":"corroborated","source_backlink":True}]}
                        for i,s,v in [(7,"metal_archives","1"),(8,"beatport","8"),(1,"metal_archives","1a")]],"release_group_hints":[]}
        expected={"registry_sources":len(reg["sources"]),"identity_edges":5,"sources_with_edges":3,
                 "distinct_by_entity":{"artist":2,"recording":1,"work":1},
                 "by_source":{"metal_archives":{"artist_edges":3,"artist_distinct":2},
                              "the_session":{"work_edges":1,"work_distinct":1},
                              "vocadb":{"recording_edges":1,"recording_distinct":1}}}
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/"x.gz"
            with gzip.open(p,"wt") as f:
                for row in rows: f.write(json.dumps(row)+"\n")
            expected["edge_sha256"]=file_sha256(p)
            r=scan(p,expected,reg,{gid(1)},{gid(1)},set(),prior)
            self.assertEqual(r["artist_overlap"],1)
            self.assertEqual(r["artist_absent"],1)
            self.assertEqual(r["recording_absent"],1)
            self.assertEqual(r["combined_source_coverage"],4)
            self.assertEqual(r["prior_pairs_in_census"],1)
            self.assertEqual(r["prior_source_id_conflicts"],1)
            self.assertEqual({x["source"] for x in r["supplemental_pairs"]},{"beatport"})
            self.assertEqual({x["mbid"] for x in r["candidate_selection"]},{gid(2),gid(6)})
            with self.assertRaisesRegex(ValueError,"digest"):
                scan(p,{**expected,"edge_sha256":"0"*64},reg,set(),set(),set(),prior)

if __name__=="__main__": unittest.main()

import json,sqlite3,tempfile,unittest
from pathlib import Path
from aria_source_index import digest
from aria_reference_link_inventory import init,summarize
from aria_reference_candidate_lookup import project,SCOPE,EVIDENCE
from aria_index_static_lookup import exact_rows
class ReferenceCandidateLookupTest(unittest.TestCase):
    def test_multi_only_and_exact_case_sensitive_native_reverse(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d);database=p/"inventory.sqlite";summary=p/"summary.json";out=p/"packs"
            db=sqlite3.connect(database);init(db)
            db.executemany("INSERT INTO entity_keys VALUES(?,?,?)",[
                ("artist",1,"00000000-0000-0000-0000-000000000001"),("artist",2,"00000000-0000-0000-0000-000000000002"),
                ("artist",3,"00000000-0000-0000-0000-000000000003")])
            db.executemany("INSERT INTO raw_links VALUES(?,?,?,?,?)",[
                ("artist",1,"ams","123","type"),("artist",1,"spotify","AbCd","type"),("artist",1,"youtube_music","UCabc","type"),
                ("artist",2,"spotify","abcd","type"),("artist",3,"spotify","ambiguous1","type"),("artist",3,"spotify","ambiguous2","type"),
                ("artist",3,"ams","345","type")])
            counts=summarize(db);db.commit();db.close()
            summary.write_text(json.dumps(dict(schema="aria-reference-url-candidates-v1",scope=SCOPE,snapshot="20261226-002605",database_sha256=digest(database),counts=counts)))
            root,proof=project(database,summary,out)
            exact=list(exact_rows(out,root,"reference_native/artist/spotify","AbCd"))
            self.assertEqual(len(exact),1);self.assertEqual(exact[0]["evidence"],EVIDENCE)
            self.assertEqual(len(exact[0]["references"]),3)
            self.assertEqual(list(exact_rows(out,root,"reference_native/artist/spotify","abcd")),[])
            self.assertEqual(list(exact_rows(out,root,"reference_native/artist/ams","345")),[])
            reverse=list(exact_rows(out,root,"reference_mbid/artist",exact[0]["identity"]["id"]))
            self.assertEqual(reverse[0]["references"],exact[0]["references"])
            self.assertFalse(proof["public_admission"])
            self.assertEqual(proof["counts"]["reference_mbid/artist"],1)
if __name__=="__main__":unittest.main()

import sqlite3
import tempfile
import unittest
from pathlib import Path
from catalog_musicbrainz_compact_shard import synthetic_id
from catalog_recording_tag_global_eligibility import SCHEMA,CORE,load_core
from catalog_recording_tag_taxonomy_capacity import load_taxonomy_tags,taxonomy_query
from catalog_musicbrainz_single_pass import load_core_single_pass,load_taxonomy_single_pass
from test_catalog_recording_tag_global_eligibility import GlobalEligibilityTest,archive

class SinglePassTest(unittest.TestCase):
    def fixture(self,root,reverse):
        derived,core,rows=GlobalEligibilityTest().fixture(root)
        for row in rows["recording"]:
            row[1]=str(synthetic_id(int(row[0])))
        if reverse:
            rows=dict(reversed(list(rows.items())))
        archive(core,rows)
        # Exercise both tag-first and recording-tag-first explicitly.
        if reverse:
            archive(derived,{"tag":[["1","jazz fusion",""],["2","jazz fusion rock",""]],
                "recording_tag":[["1","1","3",""],["4","1","1",""],["6","2","99",""]]})
        return derived,core

    def test_projection_and_histogram_parity_in_both_orders(self):
        for reverse in (False,True):
            with self.subTest(reverse=reverse), tempfile.TemporaryDirectory() as tmp:
                root=Path(tmp)
                derived,core=self.fixture(root,reverse)
                names={"jazz fusion":"Jazz Fusion","absent":"Absent"}
                old,new=sqlite3.connect(":memory:"),sqlite3.connect(":memory:")
                for db in (old,new):
                    db.executescript(SCHEMA)
                    db.execute("CREATE TABLE taxonomy_genre(tag_name TEXT PRIMARY KEY)")
                    db.executemany("INSERT INTO taxonomy_genre VALUES (?)",((n,) for n in names))
                c1=load_taxonomy_tags(old,derived,names)
                c2=load_taxonomy_single_pass(new,derived,names,root)
                self.assertEqual(c1,c2)
                load_core(old,core,c1,include_recording_identity=True)
                load_core_single_pass(new,core,c2,root)
                for table in CORE|{"tag","recording_tag","recording_identity"}:
                    sql='SELECT * FROM "'+table+'" ORDER BY 1,2'
                    if table=="isrc":
                        sql='SELECT * FROM isrc ORDER BY 1'
                    self.assertEqual(old.execute(sql).fetchall(),new.execute(sql).fetchall(),table)
                query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
                self.assertEqual(old.execute(taxonomy_query(query)).fetchall(),new.execute(taxonomy_query(query)).fetchall())
                old.close();new.close()

    def test_spool_budget_fails_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            derived,core=self.fixture(root,False)
            db=sqlite3.connect(":memory:")
            db.executescript(SCHEMA)
            with self.assertRaisesRegex(ValueError,"spool exceeds"):
                load_taxonomy_single_pass(db,derived,{"jazz fusion":"Jazz Fusion"},root,0)
            db.close()
            derived,core=self.fixture(root,True)
            db=sqlite3.connect(":memory:")
            db.executescript(SCHEMA)
            with self.assertRaisesRegex(ValueError,"spool exceeds"):
                load_core_single_pass(db,core,{1},root,0)
            db.close()

if __name__=="__main__":
    unittest.main()

import random
import sqlite3
import tempfile
import time
import unittest
from pathlib import Path
from catalog_musicbrainz_compact_shard import synthetic_id
from catalog_musicbrainz_shard_projection import from_projection
from catalog_musicbrainz_fast_projection import materialize,from_materialized,tiers_for
from test_catalog_musicbrainz_shard_projection import ShardProjectionTest

class FastProjectionTest(unittest.TestCase):
    def test_fixture_equivalence_and_mismatch(self):
        with tempfile.TemporaryDirectory() as temp:
            db,query,tiers=ShardProjectionTest().setup_projection(Path(temp))
            with db:
                materialize(db,query)
                args=(synthetic_id(999),"jazz fusion",1800000000,12,tiers)
                self.assertEqual(from_projection(db,query,*args),from_materialized(db,*args))
                with self.assertRaisesRegex(ValueError,"histogram mismatch"):
                    from_materialized(db,*args[:-1],{3:1})
            db.close()

    def test_missing_identity_rejected_atomically(self):
        with tempfile.TemporaryDirectory() as temp:
            db,query,_=ShardProjectionTest().setup_projection(Path(temp))
            with db:
                db.execute("DELETE FROM recording_identity WHERE id=1")
                with self.assertRaisesRegex(ValueError,"incomplete recording"):
                    materialize(db,query)
                self.assertIsNone(db.execute("SELECT name FROM sqlite_master WHERE name='fast_eligible'").fetchone())
            db.close()

    def test_full_ties_and_shared_population_benchmark(self):
        from catalog_recording_tag_global_eligibility import SCHEMA
        query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
        db=sqlite3.connect(":memory:")
        db.executescript(SCHEMA)
        db.execute("CREATE TABLE recording_identity(id INTEGER PRIMARY KEY,gid TEXT NOT NULL UNIQUE)")
        n=3000
        tags=["genre "+str(i) for i in range(12)]
        db.executemany("INSERT INTO tag VALUES (?,?)",enumerate(tags,1))
        db.execute("INSERT INTO artist VALUES (1,?)",(str(synthetic_id(90000)),))
        db.execute("INSERT INTO artist_credit VALUES (1,1)")
        db.execute("INSERT INTO artist_credit_name VALUES (1,0,1)")
        db.execute("INSERT INTO medium VALUES (1,1)")
        db.execute('INSERT INTO "release" VALUES (1,1,1)')
        db.execute("INSERT INTO release_status VALUES (1,'Official')")
        db.execute("INSERT INTO release_group VALUES (1,1)")
        db.execute("INSERT INTO release_group_primary_type VALUES (1,'Album')")
        db.executemany("INSERT INTO recording VALUES (?,1,0)",((i,) for i in range(1,n+1)))
        db.executemany("INSERT INTO recording_identity VALUES (?,?)",((i,str(synthetic_id(i))) for i in range(1,n+1)))
        db.executemany("INSERT INTO track VALUES (?,1,1,0)",((i,) for i in range(1,n+1)))
        rng=random.Random(71)
        inputs=[]
        for j,tag in enumerate(tags,1):
            counts={}
            for i in range(1,n+1):
                v=1 if j==12 else (10 if i<=7 else 9 if i<=19 else rng.randint(1,8))
                inputs.append((i,j,v))
                counts[v]=counts.get(v,0)+1
            if j==1: first=counts
        db.executemany("INSERT INTO recording_tag VALUES (?,?,?)",inputs)
        db.execute("CREATE INDEX recording_tag_tag ON recording_tag(tag)")
        expected={tag:{} for tag in tags}
        for _,j,v in inputs:
            bucket=expected[tags[j-1]]
            bucket[v]=bucket.get(v,0)+1
        start=time.perf_counter()
        old=[from_projection(db,query,synthetic_id(10000+j),tag,1800000000,12,expected[tag]) for j,tag in enumerate(tags)]
        old_seconds=time.perf_counter()-start
        start=time.perf_counter()
        materialize(db,query)
        prep_seconds=time.perf_counter()-start
        start=time.perf_counter()
        new=[from_materialized(db,synthetic_id(10000+j),tag,1800000000,12,expected[tag]) for j,tag in enumerate(tags)]
        export_seconds=time.perf_counter()-start
        self.assertEqual(old,new)
        self.assertEqual(("fits",19),(new[0].status,new[0].complete_rows))
        self.assertEqual(("tie_overflow",3000,None),(new[-1].status,new[-1].complete_rows,new[-1].payload))
        # A complete 2212-row tie fits only under the explicitly expanded cap.
        db.execute("DELETE FROM fast_association WHERE tag=12 AND recording>2212")
        expanded=from_materialized(db,synthetic_id(10012),tags[-1],1800000000,12,{1:2212},cap=2304)
        baseline=from_materialized(db,synthetic_id(10012),tags[-1],1800000000,12,{1:2212})
        self.assertEqual(("fits",2212,2212),(expanded.status,expanded.complete_rows,expanded.tied))
        self.assertIsNotNone(expanded.payload)
        self.assertEqual(("tie_overflow",2212,None),(baseline.status,baseline.complete_rows,baseline.payload))
        self.assertEqual(n,db.execute("SELECT COUNT(*) FROM fast_eligible").fetchone()[0])
        print(f"MB_FAST_BENCHMARK synthetic=true recordings={n} associations={len(inputs)} tags={len(tags)} old_seconds={old_seconds:.6f} prepare_seconds={prep_seconds:.6f} export_seconds={export_seconds:.6f}")
        db.close()

if __name__=="__main__":
    unittest.main()

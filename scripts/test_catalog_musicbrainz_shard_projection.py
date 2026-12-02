import sqlite3
import tempfile
import unittest
from pathlib import Path
from catalog_recording_tag_global_eligibility import audit
from catalog_musicbrainz_compact_shard import synthetic_id
from catalog_musicbrainz_shard_projection import from_projection
from test_catalog_recording_tag_global_eligibility import GlobalEligibilityTest

class ShardProjectionTest(unittest.TestCase):
    def setup_projection(self,root):
        derived,core,_=GlobalEligibilityTest().fixture(root)
        query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
        path=root/"projection.sqlite"
        report=audit(derived,core,path,query)
        tiers={r["net_votes"]:r["recording_tag_rows"] for r in report["histogram"]
               if r["tag_name"]=="jazz fusion" and r["eligibility"]=="eligible_official_nonvideo" and r["net_votes"]>0}
        db=sqlite3.connect(path)
        db.execute("CREATE TABLE recording_identity(id INTEGER PRIMARY KEY,gid TEXT NOT NULL)")
        db.executemany("INSERT INTO recording_identity VALUES (?,?)",[(i,str(synthetic_id(i))) for i in range(1,9)])
        return db,query,tiers

    def test_same_eligibility_and_ordered_credits_as_aggregate(self):
        with tempfile.TemporaryDirectory() as temp:
            db,query,tiers=self.setup_projection(Path(temp))
            with db:
                self.assertEqual({3:1,1:1},tiers)
                r=from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
                self.assertEqual(("underfilled",2,2),(r.status,r.eligible,r.complete_rows))
                self.assertIn(synthetic_id(1).bytes,r.payload)
                self.assertIn(synthetic_id(4).bytes,r.payload)
                self.assertNotIn(synthetic_id(2).bytes,r.payload)
                self.assertNotIn(synthetic_id(3).bytes,r.payload)
                self.assertIn(synthetic_id(0x10).bytes+synthetic_id(0x11).bytes,r.payload)
            db.close()

    def test_histogram_mismatch_and_missing_identity_are_hard_failures(self):
        with tempfile.TemporaryDirectory() as temp:
            db,query,tiers=self.setup_projection(Path(temp))
            with db:
                with self.assertRaisesRegex(ValueError,"histogram mismatch"):
                    from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,{3:1})
                db.execute("DELETE FROM recording_identity WHERE id=1")
                with self.assertRaisesRegex(ValueError,"missing recording"):
                    from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
            db.close()

    def test_credit_position_gap_and_duplicate_canonical_recording_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            db,query,tiers=self.setup_projection(Path(temp))
            with db:
                db.execute("UPDATE artist_credit_name SET position=2 WHERE artist_credit=1 AND position=1")
                with self.assertRaisesRegex(ValueError,"ordered artist credit"):
                    from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
                db.execute("UPDATE artist_credit_name SET position=1 WHERE artist_credit=1 AND position=2")
                db.execute("UPDATE recording_identity SET gid=? WHERE id=4",(str(synthetic_id(1)),))
                with self.assertRaisesRegex(ValueError,"duplicate recording"):
                    from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
            db.close()

if __name__=="__main__":
    unittest.main()

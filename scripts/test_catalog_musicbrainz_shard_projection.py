import sqlite3
import tempfile
import unittest
from pathlib import Path
from catalog_recording_tag_global_eligibility import TAGS, audit
from catalog_musicbrainz_shard_export_audit import prove
from catalog_musicbrainz_compact_shard import synthetic_id
from catalog_musicbrainz_shard_projection import from_projection
from test_catalog_recording_tag_global_eligibility import GlobalEligibilityTest, archive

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
        db.executemany("INSERT INTO recording_identity VALUES (?,?)",[(i,str(synthetic_id(i))) for i in range(1,11)])
        return db,query,tiers

    def test_same_eligibility_and_ordered_credits_as_aggregate(self):
        with tempfile.TemporaryDirectory() as temp:
            db,query,tiers=self.setup_projection(Path(temp))
            with db:
                self.assertEqual({6:1,3:1,1:1},tiers)
                r=from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
                self.assertEqual(("underfilled",3,3),(r.status,r.eligible,r.complete_rows))
                self.assertIn(synthetic_id(1).bytes,r.payload)
                self.assertIn(synthetic_id(4).bytes,r.payload)
                self.assertIn(synthetic_id(10).bytes,r.payload)
                self.assertNotIn(synthetic_id(2).bytes,r.payload)
                self.assertNotIn(synthetic_id(3).bytes,r.payload)
                self.assertNotIn(synthetic_id(9).bytes,r.payload)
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
                with self.assertRaisesRegex(ValueError,"eligible vote histogram mismatch"):
                    from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
                db.execute("UPDATE artist_credit_name SET position=1 WHERE artist_credit=1 AND position=2")
                db.execute("UPDATE recording_identity SET gid=? WHERE id=4",(str(synthetic_id(1)),))
                with self.assertRaisesRegex(ValueError,"duplicate recording"):
                    from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
            db.close()

    def test_archive_identity_projection_is_opt_in_and_matches_export(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            derived,core,tables=GlobalEligibilityTest().fixture(root)
            for fields in tables["recording"]:
                fields[1]=str(synthetic_id(int(fields[0])))
            archive(core,tables)
            query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            plain=audit(derived,core,root/"plain.sqlite",query)
            projected=audit(derived,core,root/"identity.sqlite",query,include_recording_identity=True)
            self.assertEqual(plain,projected)
            with sqlite3.connect(root/"plain.sqlite") as db:
                self.assertIsNone(db.execute("SELECT name FROM sqlite_master WHERE name='recording_identity'").fetchone())
            tiers={r["net_votes"]:r["recording_tag_rows"] for r in projected["histogram"]
                   if r["tag_name"]=="jazz fusion" and r["eligibility"]=="eligible_official_nonvideo" and r["net_votes"]>0}
            with sqlite3.connect(root/"identity.sqlite") as db:
                self.assertIsNone(db.execute("SELECT gid FROM recording_identity WHERE id=6").fetchone())
                r=from_projection(db,query,synthetic_id(999),"jazz fusion",1_800_000_000,12,tiers)
                self.assertEqual(("underfilled",3,3),(r.status,r.eligible,r.complete_rows))
                self.assertIn(synthetic_id(1).bytes,r.payload)
                self.assertIn(synthetic_id(4).bytes,r.payload)

    def test_archive_identity_projection_rejects_bad_and_duplicate_uuids(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            derived,core,tables=GlobalEligibilityTest().fixture(root)
            query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            for fields in tables["recording"]:
                fields[1]=str(synthetic_id(int(fields[0])))
            for index,value,error in [
                (0,"not-a-uuid",ValueError),
                (0,"00000000-0000-0000-0000-000000000000",ValueError),
                (0,str(synthetic_id(2)),sqlite3.IntegrityError),
            ]:
                previous=tables["recording"][index][1]
                tables["recording"][index][1]=value
                archive(core,tables)
                with self.assertRaises(error):
                    audit(derived,core,root/"bad.sqlite",query,include_recording_identity=True)
                (root/"bad.sqlite").unlink()
                tables["recording"][index][1]=previous

    def test_ephemeral_audit_checks_reference_and_reports_only_aggregates(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            derived,core,tables=GlobalEligibilityTest().fixture(root)
            for fields in tables["recording"]:
                fields[1]=str(synthetic_id(int(fields[0])))
            tables["genre"]=[[str(i),str(synthetic_id(900+i)),tag,"","0",""]
                             for i,tag in enumerate(TAGS,1)]
            archive(core,tables)
            query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            snapshot="20261128-002205"
            reference=audit(derived,core,root/"reference.sqlite",query)
            reference["snapshot"]=snapshot
            encoded=[]
            result=prove(core,derived,root/"proof.sqlite",query,snapshot,reference,
                         on_encoded=lambda genre,tag,shard: encoded.append((genre,tag,shard)))
            self.assertEqual(12,len(encoded))
            self.assertEqual(set(TAGS),{tag for _,tag,_ in encoded})
            self.assertTrue(all(genre.int!=0 for genre,_,_ in encoded))
            self.assertTrue(result["independent_histogram_verified"])
            self.assertFalse(result["real_payloads_retained"])
            self.assertEqual(set(TAGS),{r["tag"] for r in result["scenarios"]})
            jazz=next(r for r in result["scenarios"] if r["tag"]=="jazz fusion")
            self.assertEqual(("underfilled",3,3),(jazz["status"],jazz["eligible"],jazz["complete_rows"]))
            self.assertGreater(jazz["encoded_bytes"],0)
            self.assertEqual({"tag","status","eligible","cutoff","above","tied","complete_rows","encoded_bytes"},set(jazz))
            self.assertNotIn(str(synthetic_id(1)),str(result))
            with self.assertRaisesRegex(ValueError,"snapshot/scope"):
                prove(core,derived,root/"other.sqlite",query,"20261129-002205",reference)
            reference["histogram"][0]["recording_tag_rows"]+=1
            with self.assertRaisesRegex(ValueError,"histogram mismatch"):
                prove(core,derived,root/"bad-reference.sqlite",query,snapshot,reference)

if __name__=="__main__":
    unittest.main()

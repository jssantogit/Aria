import sqlite3,unittest
from aria_index_genre_induction import project
class InductionTest(unittest.TestCase):
    def test_directional_claims_and_conflicts(self):
        db=sqlite3.connect(":memory:")
        try:
            for name in ("base","bank","mbctx","result"):db.execute("ATTACH DATABASE ':memory:' AS "+name)
            db.executescript("""
            CREATE TABLE base.full_genre(id,mbid,tag);
            CREATE TABLE base.global_direct_genre(entity,entity_id,genre,votes);
            CREATE TABLE base.full_genre_quarantine(recording,genre);
            CREATE TABLE base.disc_recording(id,mbid,credit_id,is_video);
            CREATE TABLE base.disc_credit(id,expected_artists);
            CREATE TABLE base.disc_credit_artist(artist,credit,position);
            CREATE TABLE base.disc_artist(id,mbid,name);
            CREATE TABLE base.disc_group(id,mbid,credit_id,primary_type);
            CREATE TABLE base.disc_group_type(id,name);
            CREATE TABLE bank.route(id,genre_mbid);
            CREATE TABLE bank.route_parent(route,parent);
            CREATE TABLE bank.route_release_group(route,release_group);
            CREATE TABLE bank.route_recording(route,recording);
            CREATE TABLE bank.route_artist(route,artist,direct_votes,inference_class,inference_support,inference_sample);
            CREATE TABLE mbctx.route_recording_context(route,recording,solo_artist,existing_recording_membership);
            INSERT INTO base.full_genre VALUES(1,x'01','metal'),(2,x'02','progressive metal'),(3,x'03','nu metal');
            INSERT INTO bank.route VALUES('metal',x'01'),('progressive metal',x'02'),('nu metal',x'03');
            INSERT INTO bank.route_parent VALUES('progressive metal','metal'),('nu metal','metal');
            INSERT INTO base.disc_artist VALUES(1,x'11','Band'),(2,x'12','Unclassified');
            INSERT INTO base.disc_credit VALUES(1,1),(2,1);
            INSERT INTO base.disc_credit_artist VALUES(1,1,0),(2,2,0);
            INSERT INTO bank.route_artist VALUES('progressive metal',1,2,NULL,NULL,NULL);
            INSERT INTO base.disc_recording VALUES(1,x'21',1,0),(2,x'22',1,0),(3,x'23',1,0),(4,x'24',1,0),(5,x'25',1,1),
              (6,x'26',2,0),(7,x'27',2,0),(8,x'28',2,0),(9,x'29',2,0);
            INSERT INTO bank.route_recording VALUES('nu metal',2),('metal',3),('progressive metal',6),('progressive metal',7),('progressive metal',8),('nu metal',9);
            INSERT INTO base.global_direct_genre VALUES('recording',4,2,-1);
            INSERT INTO mbctx.route_recording_context VALUES('progressive metal',1,1,0),('progressive metal',2,1,0),('progressive metal',3,1,0),('progressive metal',4,1,0),('progressive metal',5,1,0);
            INSERT INTO base.disc_group_type VALUES(1,'Album');
            INSERT INTO base.disc_group VALUES(10,x'31',1,1),(11,x'32',1,1),(12,x'33',1,1),(13,x'34',1,1);
            INSERT INTO bank.route_release_group VALUES('nu metal',11),('metal',12);
            INSERT INTO base.global_direct_genre VALUES('release_group',13,2,-1);
            """)
            stats,bad,routes=project(db)
            self.assertTrue(not any(bad.values()))
            self.assertEqual(db.execute("SELECT recording FROM result.induced_recording ORDER BY recording").fetchall(),[(1,),(3,)])
            self.assertEqual(db.execute("SELECT release_group FROM result.induced_group ORDER BY release_group").fetchall(),[(10,),(12,)])
            self.assertEqual(db.execute("SELECT route,artist,support,sample,agreement_bp FROM result.induced_artist").fetchall(),[("progressive metal",2,3,4,7500)])
            self.assertEqual(stats["induced_recording_pairs"],2)
            self.assertEqual(stats["induced_artist_pairs"],1)
        finally:db.close()
if __name__=="__main__":unittest.main()

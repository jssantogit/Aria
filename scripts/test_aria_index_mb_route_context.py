import sqlite3,unittest,uuid
from aria_index_mb_route_context import project
class RelatedTest(unittest.TestCase):
    def test_context_and_exclusions(self):
        mid=uuid.UUID(int=1).bytes
        with sqlite3.connect(":memory:") as db:
            for n in ("base","bank"):db.execute("ATTACH DATABASE ':memory:' AS "+n)
            db.executescript("""
            CREATE TABLE base.full_genre(id,mbid,tag);
            CREATE TABLE base.global_direct_genre(entity,entity_id,genre,votes);
            CREATE TABLE base.full_genre_quarantine(recording,genre);
            CREATE TABLE base.disc_group_recording(release_group,recording);
            CREATE TABLE base.disc_recording(id,credit_id,is_video);
            CREATE TABLE base.disc_credit(id,expected_artists);
            CREATE TABLE base.disc_credit_artist(artist,credit,position);
            CREATE TABLE base.disc_artist(id,name);
            CREATE TABLE bank.route(id,genre_mbid);
            CREATE TABLE bank.route_release_group(route,release_group);
            CREATE TABLE bank.route_recording(route,recording);
            CREATE TABLE bank.route_artist(route,artist,direct_votes,inference_class,inference_support,inference_sample);
            """)
            db.executemany("INSERT INTO base.full_genre VALUES(?,?,?)",[(1,mid,"rock"),(2,uuid.UUID(int=2).bytes,"non-music")])
            db.execute("INSERT INTO bank.route VALUES('rock',?)",(mid,))
            db.execute("INSERT INTO bank.route_release_group VALUES('rock',10)")
            db.execute("INSERT INTO bank.route_recording VALUES('rock',1)")
            db.executemany("INSERT INTO bank.route_artist VALUES('rock',?,?,?,?,?)",[(1,1,None,None,None),(2,0,"predominant_inferred",5,7),(3,0,"secondary_inferred",3,10)])
            db.executemany("INSERT INTO base.disc_artist VALUES(?,?)",[(1,"A"),(2,"B"),(3,"C")])
            db.executemany("INSERT INTO base.disc_credit VALUES(?,?)",[(1,1),(2,1),(3,1),(4,2)])
            db.executemany("INSERT INTO base.disc_credit_artist VALUES(?,?,?)",[(1,1,0),(2,2,0),(3,3,0),(1,4,0),(2,4,1)])
            db.executemany("INSERT INTO base.disc_recording VALUES(?,?,?)",[(1,1,0),(2,1,0),(3,2,0),(4,3,0),(5,4,0),(6,1,1),(7,1,0),(8,1,0),(9,1,0),(10,4,0)])
            db.executemany("INSERT INTO base.disc_group_recording VALUES(10,?)",[(1,),(5,),(6,),(7,),(8,),(9,)])
            db.executemany("INSERT INTO base.global_direct_genre VALUES('recording',?,?,?)",[(7,1,-1),(8,2,1)])
            db.execute("INSERT INTO base.full_genre_quarantine VALUES(9,1)")
            counts,detail=project(db)
            self.assertEqual(counts["context_pairs"],4)
            self.assertEqual(counts["context_only_pairs"],3)
            self.assertEqual(counts["new_recording_genre_grants"],0)
            self.assertEqual(db.execute("SELECT recording FROM route_recording_context ORDER BY recording").fetchall(),[(1,),(2,),(3,),(5,)])
            self.assertEqual(db.execute("SELECT tagged_official_groups,artist_evidence,existing_recording_membership FROM route_recording_context WHERE recording=1").fetchone(),(1,"artist_direct_positive",1))
            self.assertEqual(db.execute("SELECT artist_evidence FROM route_recording_context WHERE recording=5").fetchone(),(None,))
if __name__=="__main__":unittest.main()

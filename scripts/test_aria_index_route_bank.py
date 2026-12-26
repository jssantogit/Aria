import sqlite3,unittest,uuid
from aria_index_route_bank import project

class RouteBank(unittest.TestCase):
    def test_source_evidence_boundaries(self):
        uid=lambda n:uuid.UUID(int=n).bytes
        mid=str(uuid.UUID(int=1))
        routes={"rock":dict(title="Rock",mb_genre=mid,state="existing_source_mapping",kind="editorial_route",parents=[]),
                "unknown":dict(title="Unknown",mb_genre=None,state="unresolved",kind="editorial_route",parents=[])}
        with sqlite3.connect(":memory:") as db:
            db.execute("ATTACH DATABASE ':memory:' AS base")
            db.execute("ATTACH DATABASE ':memory:' AS inf")
            db.executescript("""
            CREATE TABLE base.full_genre(id,mbid);
            CREATE TABLE base.global_direct_genre(entity,entity_id,genre,votes);
            CREATE TABLE base.disc_recording(id,mbid,is_video);
            CREATE TABLE base.full_genre_quarantine(recording,genre);
            CREATE TABLE base.full_recording_genre(recording,genre);
            CREATE TABLE base.disc_artist(id,mbid);
            CREATE TABLE base.disc_group(id,mbid);
            CREATE TABLE inf.global_artist_genre_inference(genre_id,artist_id,artist_mbid,classification,support,classified_recordings,agreement_bp,disposition);
            """)
            db.execute("INSERT INTO base.full_genre VALUES(1,?)",(uid(1),))
            db.executemany("INSERT INTO base.disc_recording VALUES(?,?,?)",[(i,uid(i+100),int(i==4)) for i in range(1,7)])
            db.executemany("INSERT INTO base.global_direct_genre VALUES(?,?,?,?)",[
              ("recording",1,1,3),("recording",3,1,-1),("recording",4,1,2),("recording",5,1,3),
              ("artist",1,1,2),("artist",3,1,-1),("release_group",1,1,2)])
            db.executemany("INSERT INTO base.full_recording_genre VALUES(?,1)",[(1,),(2,),(3,),(4,),(5,)])
            db.execute("INSERT INTO base.full_genre_quarantine VALUES(5,1)")
            db.executemany("INSERT INTO base.disc_artist VALUES(?,?)",[(i,uid(i+200)) for i in range(1,4)])
            db.execute("INSERT INTO base.disc_group VALUES(1,?)",(uid(301),))
            db.executemany("INSERT INTO inf.global_artist_genre_inference VALUES(1,?,?, 'predominant_inferred',5,6,8333,?)",[(1,uid(201),"corroborates_direct_artist_vote"),(2,uid(202),"candidate_new_artist_style"),(3,uid(203),"quarantine_negative_artist_vote")])
            counts,details=project(db,routes)
            self.assertEqual(counts["recording_pairs"],2)
            self.assertEqual(counts["direct_recording_pairs"],1)
            self.assertEqual(counts["prior_confirmed_pairs"],2)
            self.assertEqual(counts["artist_pairs"],2)
            self.assertEqual(counts["predominant_inference_only_pairs"],1)
            self.assertEqual(counts["release_group_pairs"],1)
            self.assertEqual(db.execute("SELECT recording FROM route_recording ORDER BY recording").fetchall(),[(1,),(2,)])
if __name__=="__main__":unittest.main()

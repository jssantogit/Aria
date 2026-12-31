import sqlite3,unittest,uuid
from aria_index_global_artist_inference import project
class GlobalInferenceTest(unittest.TestCase):
    def test_distinct_solo_tracks_negative_evidence_and_classification(self):
        db=sqlite3.connect(":memory:");db.execute("ATTACH DATABASE ':memory:' AS base")
        db.executescript("""
         CREATE TABLE base.global_direct_genre(entity TEXT,entity_id INTEGER,genre INTEGER,votes INTEGER,PRIMARY KEY(entity,entity_id,genre));
         CREATE TABLE base.full_recording_genre(genre INTEGER,recording INTEGER,votes INTEGER);
         CREATE TABLE base.full_genre_quarantine(genre INTEGER,recording INTEGER);
         CREATE TABLE base.disc_recording(id INTEGER,mbid BLOB,credit_id INTEGER,is_video INTEGER);
         CREATE TABLE base.disc_credit(id INTEGER,expected_artists INTEGER);
         CREATE TABLE base.disc_credit_artist(credit INTEGER,position INTEGER,artist INTEGER);
         CREATE TABLE base.disc_artist(id INTEGER,mbid BLOB,name TEXT);
         CREATE TABLE base.full_genre(id INTEGER,mbid BLOB,tag TEXT);
         CREATE TABLE base.signed_recording_genre(recording BLOB,genre BLOB);
         CREATE TABLE base.inferred_artist_genre(artist_id INTEGER,genre_id INTEGER);
         INSERT INTO base.disc_credit VALUES(1,1),(2,2);
         INSERT INTO base.disc_credit_artist VALUES(1,0,1),(2,0,1),(2,1,2);
         INSERT INTO base.global_direct_genre VALUES('recording',1,1,1),('recording',2,1,2),('recording',3,1,1),('recording',4,2,1),('recording',5,1,1),('recording',6,1,1),('recording',7,1,-1),('artist',1,1,-1);
         INSERT INTO base.full_recording_genre VALUES(1,1,1),(1,7,1);
         """)
        db.executemany("INSERT INTO base.disc_recording VALUES(?,?,?,?)",[(i,uuid.UUID(int=i+20).bytes,2 if i==5 else 1,int(i==6)) for i in range(1,8)])
        db.execute("INSERT INTO base.disc_artist VALUES(1,?,'Artist')",(uuid.UUID(int=1).bytes,))
        db.executemany("INSERT INTO base.full_genre VALUES(?,?,?)",[(1,uuid.UUID(int=3).bytes,"prog metal"),(2,uuid.UUID(int=4).bytes,"nu metal")])
        s=project(db)
        self.assertEqual(s["solo_classified_recordings"],4)
        self.assertEqual(s["negative_artist_vote_conflicts"],1)
        self.assertEqual(s["predominant_pairs_nonconflicting"],0)
        self.assertEqual(db.execute("SELECT support,classified_recordings,direct_support,confirmed_support,agreement_bp,disposition FROM global_artist_genre_inference").fetchone(),(3,4,3,1,7500,"quarantine_negative_artist_vote"))

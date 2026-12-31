import sqlite3,unittest
from aria_index_artist_genre import project
class ArtistGenreTest(unittest.TestCase):
    def test_predominant_not_outlier_and_no_recording_inheritance(self):
        db=sqlite3.connect(":memory:");db.execute("ATTACH DATABASE ':memory:' AS base")
        db.executescript("""
        CREATE TABLE base.full_artist(id,mbid,name);
        CREATE TABLE base.full_genre(id,mbid,tag);
        CREATE TABLE base.full_recording(id,mbid,credit_id);
        CREATE TABLE base.full_credit(id,expected_artists);
        CREATE TABLE base.full_credit_artist(credit,position,artist);
        CREATE TABLE base.full_recording_genre(genre,recording,votes);
        CREATE TABLE base.signed_recording_genre(recording,genre);
        CREATE TABLE base.full_genre_quarantine(genre,recording);
        INSERT INTO base.full_artist VALUES(1,x'01','Band'),(2,x'02','Guest'),(3,x'03','Various Artists');
        INSERT INTO base.full_genre VALUES(1,x'11','progressive metal'),(2,x'12','nu metal');
        INSERT INTO base.full_credit VALUES(1,1),(2,2),(3,1);
        INSERT INTO base.full_credit_artist VALUES(1,0,1),(2,0,2),(2,1,1),(3,0,3);
        """)
        db.executemany("INSERT INTO base.full_recording VALUES(?,?,1)",[(i,str(i).encode()) for i in range(1,502)])
        db.executemany("INSERT INTO base.full_recording_genre VALUES(1,?,1)",[(i,) for i in range(1,501)])
        db.execute("INSERT INTO base.full_recording_genre VALUES(2,501,1)")
        db.executemany("INSERT INTO base.full_recording VALUES(?,?,2)",[(i,str(i).encode()) for i in range(502,510)])
        db.executemany("INSERT INTO base.full_recording_genre VALUES(2,?,1)",[(i,) for i in range(502,510)])
        db.execute("INSERT INTO base.full_recording VALUES(999,x'9999',1)")
        before=db.execute("SELECT count(*) FROM base.full_recording_genre").fetchone()
        stats=project(db)
        self.assertEqual(db.execute("SELECT artist_id,tag,support,classified_recordings,classification FROM inferred_artist_genre").fetchall(),[(1,'progressive metal',500,501,'predominant_inferred')])
        self.assertEqual(stats["predominant_artists"],1)
        self.assertEqual(db.execute("SELECT count(*) FROM base.full_recording_genre").fetchone(),before)

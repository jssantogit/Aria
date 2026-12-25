import sqlite3,unittest
from aria_source_recording_plan import tables_needed,project
class RecordingPlanTest(unittest.TestCase):
    def test_independent_exact_genre_and_source_path(self):
        db=sqlite3.connect(":memory:")
        db.executescript("""
        CREATE TABLE fast_association(tag INTEGER,votes INTEGER,recording INTEGER,artist_credit INTEGER);
        CREATE TABLE artist_credit_name(artist_credit INTEGER,position INTEGER,artist INTEGER);
        CREATE TABLE recording_release_group(recording INTEGER,release_group INTEGER,primary_type TEXT);
        CREATE TABLE recording_identity(id INTEGER,gid TEXT);
        CREATE TABLE artist(id INTEGER,gid TEXT);
        CREATE TABLE tag(id INTEGER,name TEXT);
        INSERT INTO tag VALUES(1,'v-pop'),(2,'j-pop');
        INSERT INTO recording_identity VALUES(1,'rec1'),(2,'rec2'),(3,'rec3'),(4,'rec4'),(5,'rec5');
        INSERT INTO artist VALUES(1,'artist1'),(2,'artist2');
        INSERT INTO artist_credit_name VALUES(1,0,1),(2,0,2);
        INSERT INTO fast_association VALUES(1,5,1,1),(1,4,2,1),(2,7,3,1),(1,5,4,2),(1,4,5,1);
        INSERT INTO recording_release_group VALUES(1,101,'Single'),(2,102,'Album'),(3,103,'Album'),(4,104,'Single'),(5,105,'EP'),(5,106,'Album');
        """)
        tables_needed(db)
        db.executemany("INSERT INTO group_tag VALUES(?,?,?)",[(101,1,2),(102,1,1),(103,1,1),(104,1,1),(105,1,1),(106,1,-1)])
        db.executemany("INSERT INTO source_member VALUES(?,?,?)",[("artist","artist1","source-a"),("recording","rec4","source-b"),("recording","rec1","source-a")])
        db.execute("INSERT INTO existing VALUES('rec4')")
        summary,rows=project(db,cap=4)
        self.assertEqual(summary["joint_recording_genre_pairs"],3)
        self.assertEqual(summary["source_linked_recordings"],3)
        self.assertEqual(summary["missing_distinct_recordings"],2)
        self.assertEqual(len(rows),1) # same lead, direct record source wins
        self.assertEqual(rows[0]["mbid"],"rec1")
        self.assertEqual(rows[0]["source_origin"],"direct_recording_identity")
        self.assertNotIn("rec3",[r["mbid"] for r in rows]) # group genre mismatch
        self.assertNotIn("rec5",[r["mbid"] for r in rows]) # veto
        db.close()
if __name__=="__main__":unittest.main()

import sqlite3,unittest
from uuid import UUID
from aria_index_caa_front_hints import SCHEMA,prove
class CaaFrontHintsTest(unittest.TestCase):
    def test_exact_occurrence_prefers_caa_group_source_and_same_credit(self):
        db=sqlite3.connect(":memory:")
        db.execute("ATTACH DATABASE ':memory:' AS editions")
        db.executescript(SCHEMA+"""
            CREATE TABLE editions.edition(id INTEGER,mbid BLOB,release_group INTEGER,credit_id INTEGER);
            CREATE TABLE editions.edition_track(edition INTEGER,recording INTEGER,credit_id INTEGER);
            CREATE TABLE editions.edition_credit(id INTEGER,name TEXT);
            CREATE TABLE editions.edition_recording_identity(id INTEGER,mbid BLOB);
            CREATE TABLE editions.edition_group_identity(id INTEGER,mbid BLOB);
            CREATE TABLE editions.representative_edition(release_group INTEGER,edition INTEGER);
            INSERT INTO editions.edition_credit VALUES(1,'Artist'),(2,'Other');
            INSERT INTO front_release VALUES(5),(6),(7),(99);
            INSERT INTO rep_group VALUES(1,6);
            INSERT INTO editions.representative_edition VALUES(1,5);
            INSERT INTO editions.edition_track VALUES(5,10,1),(6,10,1),(7,11,2),(5,12,1),(8,13,1);
        """)
        for i,credit in [(5,1),(6,1),(7,1),(8,1)]:
            db.execute("INSERT INTO editions.edition VALUES(?,?,?,?)",(i,UUID(int=i).bytes,1,credit))
        db.execute("INSERT INTO editions.edition_group_identity VALUES(?,?)",(1,UUID(int=21).bytes))
        for i in (10,11,12,13):db.execute("INSERT INTO editions.edition_recording_identity VALUES(?,?)",(i,UUID(int=i).bytes))
        db.commit()
        stats=prove(db)
        self.assertEqual(stats["recording_hints"],2)
        self.assertEqual(db.execute("SELECT edition_id FROM recording_hint WHERE recording_mbid=?",(UUID(int=10).bytes,)).fetchone(),(6,))
        self.assertIsNone(db.execute("SELECT edition_id FROM recording_hint WHERE recording_mbid=?",(UUID(int=11).bytes,)).fetchone())
        self.assertIsNone(db.execute("SELECT edition_id FROM recording_hint WHERE recording_mbid=?",(UUID(int=13).bytes,)).fetchone())
        db.close()
if __name__=="__main__":unittest.main()

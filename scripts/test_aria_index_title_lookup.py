import sqlite3,unittest
from uuid import UUID
from aria_index_title_lookup import materialize,artists_by_name,recordings_by_artist_title

class TitleLookupTest(unittest.TestCase):
    def setUp(self):
        db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row;self.db=db
        for n in ("base","aliases","search"):db.execute("ATTACH DATABASE ':memory:' AS "+n)
        db.executescript("""
        CREATE TABLE base.disc_artist(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,name TEXT);
        CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
        CREATE TABLE base.disc_credit_artist(credit INTEGER,artist INTEGER);
        CREATE TABLE aliases.mb_explicit_alias(kind,alias_id,entity_id,name,title_key);
        CREATE TABLE aliases.mb_recording_edition_title(recording,title,title_key,track_credit);
        INSERT INTO base.disc_credit VALUES(1,'NewJeans'),(2,'Different Artist');
        INSERT INTO base.disc_credit_artist VALUES(1,1),(2,2);
        INSERT INTO aliases.mb_explicit_alias VALUES('artist',1,1,'뉴진스','뉴진스'),('recording',2,1,'Alternate','alternate');
        INSERT INTO aliases.mb_recording_edition_title VALUES(1,'NewJeans Get Up','newjeans get up',1);
        """)
        db.executemany("INSERT INTO base.disc_artist VALUES(?,?,?)",[(1,UUID(int=101).bytes,"NewJeans"),(2,UUID(int=102).bytes,"Different Artist"),(3,UUID(int=103).bytes,"NewJeans")])
        for i,t,c,v in [(1,"Get Up",1,0),(2,"Get Up",1,0),(3,"Get Up",2,0),(4,"Get Up (Live)",1,0),(5,"Get Up",1,1),(6,"!!!",1,0)]:
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,120000,?)",(i,UUID(int=i).bytes,t,c,v))
        counts=materialize(db);self.assertEqual(counts["recording_search"],6);self.assertEqual(counts["recording_search_empty"],1)
        for t in ("recording_search","artist_search","credit_search"):
            db.execute(f"CREATE TABLE search.{t} AS SELECT * FROM main.{t}")
        self.m=dict(generation="generation");self.aid=str(UUID(int=101))
    def tearDown(self):self.db.close()
    def test_artist_ambiguity_and_alias(self):
        p=artists_by_name(self.db,self.m,"NewJeans",1);self.assertEqual(len(p["rows"]),1)
        q=artists_by_name(self.db,self.m,"NewJeans",1,p["next"]);self.assertEqual(len(q["rows"]),1);self.assertIsNone(q["next"])
        a=artists_by_name(self.db,self.m,"뉴진스")["rows"][0];self.assertTrue(a["source_alias"]);self.assertFalse(a["canonical_name"])
    def test_exact_credit_and_title_alias_prefix(self):
        p=recordings_by_artist_title(self.db,self.m,self.aid,"Get Up",1)
        q=recordings_by_artist_title(self.db,self.m,self.aid,"Get Up",1,p["next"])
        self.assertEqual({p["rows"][0]["identity"]["id"],q["rows"][0]["identity"]["id"]},{str(UUID(int=1)),str(UUID(int=2))})
        self.assertIsNone(q["next"])
        alt=recordings_by_artist_title(self.db,self.m,self.aid,"Alternate")["rows"]
        self.assertEqual(len(alt),1);self.assertTrue(alt[0]["source_alias_evidence"])
        repeated=recordings_by_artist_title(self.db,self.m,self.aid,"NewJeans NewJeans Get Up")["rows"]
        self.assertEqual(len(repeated),2);self.assertTrue(repeated[0]["edition_title_evidence"]);self.assertTrue(all(not r["matched_original_normalized_title"] for r in repeated))
        self.assertEqual(len(recordings_by_artist_title(self.db,self.m,self.aid,"Get Up Live")["rows"]),1)
    def test_cursor_binding(self):
        p=recordings_by_artist_title(self.db,self.m,self.aid,"Get Up",1)
        for name,m in [("Other",self.m),("Get Up",dict(generation="new"))]:
            with self.assertRaises(ValueError):recordings_by_artist_title(self.db,m,self.aid,name,1,p["next"])
        with self.assertRaises(ValueError):recordings_by_artist_title(self.db,self.m,self.aid,"!!!")
if __name__=="__main__":unittest.main()

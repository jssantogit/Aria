import io,sqlite3,unittest,uuid
from aria_index_official_editions import SCHEMA,canonical_rows,select_representative
class EditionsTest(unittest.TestCase):
    def test_hint_not_cross_group_and_fallback(self):
        uid=lambda n:uuid.UUID(int=n).bytes
        with sqlite3.connect(":memory:") as db:
            db.execute("ATTACH DATABASE ':memory:' AS mb")
            db.executescript(SCHEMA+"""
            CREATE TABLE mb.disc_group(id,mbid,title,credit_id);
            CREATE TABLE mb.disc_recording(id);
            CREATE TABLE mb.disc_credit(id);
            INSERT INTO mb.disc_credit VALUES(1);
            INSERT INTO mb.disc_recording VALUES(1),(2);
            """)
            db.executemany("INSERT INTO mb.disc_group VALUES(?,?,?,1)",[(1,uid(100),"Album"),(2,uid(200),"Two")])
            db.executemany("INSERT INTO edition VALUES(?,?,?,?,1,1,'',NULL)",[(1,uid(1),1,"Album"),(2,uid(2),1,"Alt Album"),(3,uid(3),2,"Two")])
            db.executemany("INSERT INTO edition_track_count VALUES(?,1)",[(1,),(2,),(3,)])
            db.executemany("INSERT INTO edition_track VALUES(?,1,1,?,?,1,'1','song',1,1000)",[(1,1,1),(2,2,2),(3,3,3)])
            db.executemany("INSERT INTO canonical_release_hint VALUES(?,?,?)",[(uid(1),uid(2),uid(100)),(uid(3),uid(2),uid(200))])
            c=select_representative(db)
            self.assertEqual(c["canonical_representatives"],1)
            self.assertEqual(c["fallback_representatives"],1)
            self.assertEqual(c["canonical_hint_missing_target_or_wrong_group"],1)
            self.assertEqual(db.execute("SELECT release_group,edition FROM representative_edition ORDER BY release_group").fetchall(),[(1,2),(2,3)])
        sample="release_mbid,canonical_release_mbid,release_group_mbid\n"+",".join(str(uuid.UUID(int=n)) for n in (1,2,100))+"\n"
        self.assertEqual(list(canonical_rows(io.StringIO(sample))),[(uid(1),uid(2),uid(100))])
if __name__=="__main__":unittest.main()

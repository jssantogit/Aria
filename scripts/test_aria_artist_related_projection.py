import sqlite3,unittest,collections
from uuid import UUID
from aria_artist_related_projection import prepare,routes
class ArtistRelatedTest(unittest.TestCase):
    def test_only_exact_collaborators_and_solo_audio(self):
        db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
        db.executescript("""
          ATTACH DATABASE ':memory:' AS base;
          CREATE TABLE base.disc_artist(id INTEGER PRIMARY KEY,mbid BLOB,name TEXT);
          CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
          CREATE TABLE base.disc_credit_artist(credit INTEGER,artist INTEGER);
          CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
        """)
        for i in range(1,4):
            db.execute("INSERT INTO base.disc_artist VALUES(?,?,?)",(i,UUID(int=i).bytes,str(i)))
        db.executemany("INSERT INTO base.disc_credit VALUES(?,?)",[(1,"A"),(2,"B"),(3,"A & B"),(4,"C"),(5,"A & C")])
        db.executemany("INSERT INTO base.disc_credit_artist VALUES(?,?)",[(1,1),(2,2),(3,1),(3,2),(3,1),(4,3),(5,1),(5,3)])
        for i in range(1,26):
            credit=1 if i<=7 else 2 if i<=15 else 3 if i<=17 else 4 if i<=24 else 5
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,?,?)",(i,UUID(int=100+i).bytes,str(i),credit,120000,int(i in (15,25))))
        db.commit();summary=prepare(db)
        self.assertEqual(summary["discovery_eligible"],2)
        counts=collections.Counter();items=dict(routes(db,counts,{}))
        self.assertEqual(counts["discovery_materialized"],2)
        a=str(UUID(int=1));b=str(UUID(int=2));c=str(UUID(int=3))
        one=items[f"entity/musicbrainz_artist/{a}/aria_related_station_seed"]
        self.assertEqual(len(one),7);self.assertTrue(all(x["related_artist_id"]==b and x["credit_artist_count"]==1 and x["credit"]=="B" for x in one))
        self.assertNotIn(f"entity/musicbrainz_artist/{c}/aria_related_station_seed",items)
        self.assertEqual(len({x["identity"]["id"] for x in one}),7)
        db.close()
if __name__=="__main__":unittest.main()

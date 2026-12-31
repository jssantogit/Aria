import sqlite3,unittest,collections
from uuid import UUID
from aria_artist_authorial_projection import prepare_profiles,profiles,global_collections
class ArtistProfilesTest(unittest.TestCase):
    def test_exact_credit_dedup_sparse_and_date_buckets(self):
        db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
        db.executescript("""
        ATTACH DATABASE ':memory:' AS base;
        CREATE TABLE base.disc_artist(id INTEGER PRIMARY KEY,mbid BLOB,name TEXT);
        CREATE TABLE base.disc_credit_artist(credit INTEGER,position INTEGER,artist INTEGER);
        CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
        CREATE TEMP TABLE rec_year(recording INTEGER PRIMARY KEY,year INTEGER);
        """)
        for n in range(1,5):db.execute("INSERT INTO base.disc_artist VALUES(?,?,?)",(n,UUID(int=n).bytes,f"Artist {n}"))
        db.executemany("INSERT INTO base.disc_credit VALUES(?,?)",[(1,"Artist 1"),(2,"Artist 1 & 2"),(3,"Artist 3")])
        db.executemany("INSERT INTO base.disc_credit_artist VALUES(?,?,?)",[(1,0,1),(2,0,1),(2,1,2),(2,2,1),(3,0,3)])
        for n in range(1,16):
            credit=1 if n<=7 else 2 if n<=13 else 3
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,?,?)",(n,UUID(int=100+n).bytes,f"Track {n}",credit,120000,int(n==15)))
            db.execute("INSERT INTO rec_year VALUES(?,?)",(n,2000 if n<=13 else 2010))
        db.commit()
        c=prepare_profiles(db)
        self.assertEqual(c["artists_total"],4);self.assertEqual(c["artists_with_audio"],3)
        self.assertEqual(c["artist_station_self_sufficient"],2);self.assertEqual(c["direct_recording_artist_pairs"],20)
        self.assertEqual(c["artist_discovery_eligible"],1);self.assertEqual(c["artist_collaborations_eligible"],2);self.assertEqual(c["artist_year_playlists_eligible"],2)
        seen=collections.Counter();p=list(profiles(db,"a"*64,seen))
        self.assertEqual(len(p),3);self.assertEqual(p[0][1][0]["recordings"],13);self.assertEqual(p[1][1][0]["recordings"],6);self.assertEqual(p[1][1][0]["discovery"]["eligible_recordings"],7)
        self.assertFalse(p[2][1][0]["station"]["self_sufficient"]);self.assertIsNone(p[2][1][0]["panorama"])
        self.assertEqual(len(p[0][1][0]["years"]),1);self.assertEqual(seen["decades"],2)
        desc,members=global_collections(db,"a"*64)
        self.assertEqual({x["recipe"] for x in desc},{"global_year","global_decade"})
        self.assertTrue(all(len(v)>=6 for v in members.values()))
        db.close()
if __name__=="__main__":unittest.main()

import sqlite3, unittest
from uuid import UUID
from aria_authorial_bank_projection import attach_popularity, candidates, curated, decade_members, playlist, stable_id

class BankProjectionTest(unittest.TestCase):
    def test_full_selection_uses_distinct_credit_and_exact_year(self):
        db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
        db.execute("ATTACH DATABASE ':memory:' AS base")
        db.executescript("""
          CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
          CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
          CREATE TEMP TABLE effective_members(recording INTEGER PRIMARY KEY,tier INTEGER,evidence TEXT,eligible INTEGER);
          CREATE TEMP TABLE rec_year(recording INTEGER PRIMARY KEY,year INTEGER);
        """)
        for i in range(1,71):
            credit=i%12+1
            db.execute("INSERT OR IGNORE INTO base.disc_credit VALUES(?,?)",(credit,"Credit "+str(credit)))
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,?,?)",
                       (i,UUID(int=i).bytes,"Track "+str(i),credit,180000,int(i==69)))
            db.execute("INSERT INTO effective_members VALUES(?,?,?,?)",(i,0 if i<45 else 1,"direct" if i<45 else "inferred",int(i!=70)))
            if i!=68:db.execute("INSERT INTO rec_year VALUES(?,?)",(i,1998 if i<=35 else 1999))
        scope="genre/exact/tracks"
        all_rows=candidates(db,"effective_members",scope)[0]
        self.assertTrue(len(all_rows)>=30)
        self.assertNotIn("Track 69",[r["title"] for r in all_rows])
        self.assertNotIn("Track 70",[r["title"] for r in all_rows])
        hits=curated(all_rows)
        self.assertEqual(len(hits),len({r["identity"]["id"] for r in hits}))
        years=candidates(db,"effective_members",scope+"|year",bucket=True)
        self.assertEqual(set(years),{1998,1999})
        self.assertTrue(all(r["original_year"]==y for y,rows in years.items() for r in rows))
        self.assertNotIn("Track 68",[r["title"] for rows in years.values() for r in rows])
        decade=dict(decade_members(years))[1990]
        self.assertTrue(len(decade)>=6)
        self.assertEqual({r["original_year"] for r in decade},{1998,1999})
        a,m=playlist("genre_panorama",scope,"Aria",hits,"a"*64)
        b,_=playlist("genre_panorama",scope,"Other label",list(reversed(hits)),"b"*64)
        self.assertEqual(a["identity"],b["identity"])
        self.assertNotEqual(a["editorial_revision"],b["editorial_revision"])
        self.assertEqual(a["identity"]["id"],stable_id("aria_editorial_playlist","genre_panorama",scope))
        self.assertEqual([r["position"] for r in m],list(range(len(m))))
        self.assertIsNone(playlist("genre_panorama",scope,"Small",hits[:3],"a"*64))
        snapshot=dict(scope="aria_recording_popularity_v1",generation="a"*64,rows=[
            dict(recording_mbid=str(UUID(int=i)),spotify_plays=i,listenbrainz_listens=i)
            for i in range(1,71)])
        attach_popularity(db,snapshot,"a"*64)
        top=candidates(db,"effective_members",scope,limit=6)[0]
        self.assertEqual([r["title"] for r in top],["Track "+str(i) for i in range(68,62,-1)])
        yearly=candidates(db,"effective_members",scope,bucket=True)
        self.assertEqual(yearly[1998][0]["title"],"Track 35")
        self.assertEqual(yearly[1999][0]["title"],"Track 67")
        db.close()

if __name__=="__main__":unittest.main()

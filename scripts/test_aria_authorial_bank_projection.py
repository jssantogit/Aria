import sqlite3, unittest
from uuid import UUID
from aria_authorial_bank_projection import genre_pair, attach_popularity, candidates, curated, decade_members, playlist, stable_id

class BankProjectionTest(unittest.TestCase):
    def test_essentials_reserve_panorama_and_prioritize_membership(self):
        db=sqlite3.connect(":memory:")
        db.row_factory=sqlite3.Row
        db.executescript("""
            ATTACH DATABASE ':memory:' AS base;
            CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
            CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
            CREATE TEMP TABLE effective_members(recording INTEGER PRIMARY KEY,tier INTEGER,evidence TEXT,eligible INTEGER);
            CREATE TEMP TABLE rec_year(recording INTEGER PRIMARY KEY,year INTEGER);
        """)
        for i in range(1,81):
            db.execute("INSERT INTO base.disc_credit VALUES(?,?)",(i,str(i)))
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,?,0)",(i,UUID(int=i).bytes,str(i),i,180000))
            db.execute("INSERT INTO effective_members VALUES(?,?,?,1)",(i,int(i>10),"direct" if i<=10 else "inferred"))
        scope="genre/exact/tracks"
        panorama,essentials=genre_pair(db,scope)
        self.assertEqual((len(panorama),len(essentials)),(40,20))
        self.assertEqual([r["tier"] for r in essentials],[0]*10+[1]*10)
        self.assertEqual(len({r["identity"]["id"] for r in panorama+essentials}),60)
        db.execute("UPDATE effective_members SET eligible=0 WHERE recording>45")
        panorama,essentials=genre_pair(db,scope)
        self.assertEqual((len(panorama),len(essentials)),(40,0))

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
        self.assertEqual(candidates(db,"effective_members",scope,trending=True),{})
        snapshot.update(genre_pin="b"*64,observed_at=2*86400,native_observed_at=2*86400)
        previous=dict(snapshot,observed_at=86400,native_observed_at=86400,
            rows=[dict(r,spotify_plays=0,listenbrainz_listens=0) for r in snapshot["rows"]])
        attach_popularity(db,snapshot,"a"*64,previous)
        trending=candidates(db,"effective_members",scope,trending=True,limit=6)[0]
        self.assertEqual([r["title"] for r in trending],["Track "+str(i) for i in range(68,62,-1)])
        top=candidates(db,"effective_members",scope,limit=6)[0]
        self.assertEqual([r["title"] for r in top],["Track "+str(i) for i in range(68,62,-1)])
        yearly=candidates(db,"effective_members",scope,bucket=True)
        self.assertEqual(yearly[1998][0]["title"],"Track 35")
        self.assertEqual(yearly[1999][0]["title"],"Track 67")
        db.close()

    def test_growth_is_not_lifetime_popularity(self):
        from aria_popularity_history import growth,delta
        def sample(at,counts):
            return dict(scope="aria_recording_popularity_v1",generation="a",genre_pin="b",observed_at=at,
                rows=[dict(recording_mbid=str(UUID(int=i)),listenbrainz_listens=c)
                      for i,c in enumerate(counts,1)])
        old=sample(100,[99999,1,5,8,12])
        new=sample(86500,[99999,50,4,10,14,600])
        scores,coverage=growth(old,new)
        self.assertEqual(coverage["listenbrainz_listens"]["comparable"],4)
        self.assertEqual(scores[str(UUID(int=1))],0)
        self.assertEqual(scores[str(UUID(int=2))],1)
        self.assertNotIn(str(UUID(int=3)),scores)
        self.assertNotIn(str(UUID(int=6)),scores)
        self.assertEqual(scores[str(UUID(int=4))],scores[str(UUID(int=5))])
        for t in (99,100,86499,16*86400):self.assertEqual(growth(old,dict(new,observed_at=t))[0],{})
        chart=dict(market="BR",size=100,position=50,chart="daily")
        self.assertGreater(delta(chart,dict(chart,position=3),"ams"),0)
        for change in (dict(market="US"),dict(size=50),dict(chart="weekly")):
            self.assertIsNone(delta(chart,dict(chart,**change),"ams"))
        with self.assertRaises(ValueError):growth(old,dict(new,generation="x"))
        with self.assertRaises(ValueError):growth(old,dict(new,rows=new["rows"]*2))

if __name__=="__main__":unittest.main()

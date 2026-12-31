import sqlite3,unittest,collections
from uuid import UUID
from aria_artist_member_projection import routes
from aria_authorial_bank_projection import stable_id
class ArtistMemberTest(unittest.TestCase):
    def test_direct_credit_temporal_and_collab(self):
        d=sqlite3.connect(":memory:");d.row_factory=sqlite3.Row
        d.executescript("""
        ATTACH DATABASE ':memory:' AS base;
        ATTACH DATABASE ':memory:' AS datebank;
        CREATE TABLE base.disc_artist(id INTEGER PRIMARY KEY,mbid BLOB,name TEXT);
        CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
        CREATE TABLE datebank.recording_year(recording INTEGER PRIMARY KEY,year INTEGER);
        CREATE TEMP TABLE ca(artist INTEGER,credit INTEGER,PRIMARY KEY(artist,credit)) WITHOUT ROWID;
        CREATE TEMP TABLE cs(credit INTEGER PRIMARY KEY,n INTEGER);
        """)
        d.executemany("INSERT INTO ca VALUES(?,?)",[(1,1),(1,2),(2,2),(3,3)])
        d.executemany("INSERT INTO cs VALUES(?,?)",[(1,1),(2,2),(3,1)])
        d.executemany("INSERT INTO base.disc_credit VALUES(?,?)",[(1,"A"),(2,"A & B"),(3,"C")])
        for i in range(1,4):d.execute("INSERT INTO base.disc_artist VALUES(?,?,?)",(i,UUID(int=i).bytes,str(i)))
        for i in range(1,76):
            credit=1 if i<=61 else 2 if i<=73 else 3
            d.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,?,?)",(i,UUID(int=100+i).bytes,str(i),credit,120000,int(i==75)))
            d.execute("INSERT INTO datebank.recording_year VALUES(?,?)",(i,2000 if i<=50 else 2001 if i<=67 else 2010))
        a=str(UUID(int=1));base=f"entity/musicbrainz_artist/{a}/artist_recordings"
        def projection(mode):
            c=collections.Counter();o=collections.Counter()
            return dict(routes(d,mode,c,o,{})),c
        def recipe(k,scope=base):return "entity/aria_editorial_playlist/"+stable_id("aria_editorial_playlist",k,scope)+"/members"
        career,c=projection("career")
        self.assertEqual(c["artist_panorama"],2);self.assertEqual(c["artist_collaborations"],2)
        self.assertEqual(len(career[recipe("artist_panorama")]),40)
        collab=career[recipe("artist_collaborations")];self.assertEqual(len(collab),12);self.assertTrue(all(x["credit_artist_count"]==2 and x["artist_id"]==a for x in collab))
        years,c=projection("year")
        y=years[recipe("artist_year",base+":year:2000")];self.assertEqual(len(y),40)
        self.assertTrue(all(x["original_year"]==2000 and x["artist_id"]==a for x in y))
        decades,c=projection("decade")
        dec=decades[recipe("artist_decade",base+":decade:2000")]
        self.assertEqual(len(dec),40);self.assertEqual({r["original_year"] for r in dec},{2000,2001})
        self.assertEqual(len({r["identity"]["id"] for r in dec}),40)
        self.assertEqual(projection("career")[0],career)
        d.close()
if __name__=="__main__":unittest.main()

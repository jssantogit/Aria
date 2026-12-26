import sqlite3,unittest
from uuid import UUID
from aria_index_global_catalog_query import page_catalog,get_catalog_entity

class GlobalCatalogTest(unittest.TestCase):
    def setUp(self):
        d=sqlite3.connect(":memory:");d.row_factory=sqlite3.Row;self.db=d
        for n in ("base","editions"):d.execute("ATTACH DATABASE ':memory:' AS "+n)
        d.executescript("""
          CREATE TABLE base.disc_artist(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,name TEXT);
          CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
          CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
          CREATE TABLE base.disc_group(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,title TEXT,credit_id INTEGER,primary_type INTEGER,first_year INTEGER,first_month INTEGER,first_day INTEGER);
          CREATE TABLE base.disc_group_type(id INTEGER PRIMARY KEY,name TEXT);
          CREATE TABLE base.dc_artist(id INTEGER PRIMARY KEY,name TEXT);
          CREATE TABLE base.dc_release(id INTEGER PRIMARY KEY,title TEXT,released TEXT,artist_ids TEXT,genres TEXT,styles TEXT);
          CREATE TABLE base.dc_candidate(artist_id INTEGER,title_key TEXT,display_title TEXT,representative_release INTEGER,occurrences INTEGER,min_duration INTEGER,max_duration INTEGER,PRIMARY KEY(artist_id,title_key));
          CREATE TABLE editions.edition(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,title TEXT,credit_id INTEGER,gtin TEXT,release_group INTEGER);
          CREATE TABLE editions.edition_credit(id INTEGER PRIMARY KEY,name TEXT);
          CREATE TABLE editions.edition_group_identity(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE);
          CREATE TABLE editions.edition_track_count(edition INTEGER PRIMARY KEY,n INTEGER);
          INSERT INTO base.disc_credit VALUES(1,'Artist');
          INSERT INTO base.disc_group_type VALUES(1,'Album');
          INSERT INTO base.dc_artist VALUES(1,'Native artist'),(2,'Native 2');
          INSERT INTO base.dc_release VALUES(10,'Native release','2021','[1]','["Rock"]','["Prog Rock"]');
          INSERT INTO editions.edition_credit VALUES(1,'New source credit');
          INSERT INTO editions.edition_track_count VALUES(1,3);
        """)
        d.execute("INSERT INTO base.disc_artist VALUES(1,?,'Artist')",(UUID(int=101).bytes,))
        d.execute("INSERT INTO base.disc_group VALUES(1,?,'Group',1,1,2025,1,1)",(UUID(int=102).bytes,))
        d.execute("INSERT INTO editions.edition_group_identity VALUES(7,?)",(UUID(int=102).bytes,))
        d.execute("INSERT INTO editions.edition VALUES(1,?,'Real edition',1,NULL,7)",(UUID(int=201).bytes,))
        for i in range(1,28):d.execute("INSERT INTO base.disc_recording VALUES(?,?,?,1,210000,?)",(i,UUID(int=i).bytes,'R'+str(i),int(i%5==0)))
        for a,t in [(1,"a"),(1,"b"),(1,"c"),(2,"a")]:d.execute("INSERT INTO base.dc_candidate VALUES(?,?,?,10,2,180,185)",(a,t,t))
        self.m=dict(generation="g",components=dict(base=dict(scope="unified_musicbrainz_discogs_metadata_candidate_not_production"),editions={}))
    def tearDown(self):self.db.close()
    def gather(self,section,n=4):
        p=page_catalog(self.db,self.m,section,n);res=list(p["rows"])
        while p["next"]:
            p=page_catalog(self.db,self.m,section,n,p["next"]);res.extend(p["rows"])
        return res
    def test_unclassified_catalog_and_video_boundary(self):
        result=self.gather("recordings");self.assertEqual(len(result),22)
        self.assertEqual(len(self.gather("videos")),5)
        self.assertEqual(len({x["identity"]["id"] for x in result}),22)
        self.assertTrue(all(x["is_video"]==0 for x in result))
        self.assertEqual(get_catalog_entity(self.db,self.m,result[0]["identity"]),result[0])
    def test_native_key_and_edition_identity(self):
        result=self.gather("discogs_titles",2)
        self.assertEqual(len(result),4)
        self.assertEqual(result[-1]["identity"],dict(namespace="discogs_artist_title_key",artist_id="2",title_key="a"))
        self.assertEqual(get_catalog_entity(self.db,self.m,result[-1]["identity"]),result[-1])
        self.assertEqual(self.gather("discogs_releases")[0]["genres"],["Rock"])
        ed=self.gather("official_editions")[0]
        self.assertEqual(ed["group_mbid"],str(UUID(int=102)));self.assertEqual(ed["credit"],"New source credit")
        self.assertEqual(get_catalog_entity(self.db,self.m,ed["identity"]),ed)
    def test_foreign_stale_cursor_and_missing_entity(self):
        p=page_catalog(self.db,self.m,"recordings",2)
        for section,m in [("videos",self.m),("recordings",dict(self.m,generation="new"))]:
            with self.assertRaises(ValueError):page_catalog(self.db,m,section,2,p["next"])
        with self.assertRaises(ValueError):page_catalog(self.db,self.m,"recordings",101)
        with self.assertRaises(ValueError):get_catalog_entity(self.db,self.m,dict(namespace="discogs_release",id="01"))
        self.assertIsNone(get_catalog_entity(self.db,self.m,dict(namespace="musicbrainz_recording",id=str(UUID(int=999)))))
if __name__=="__main__":unittest.main()

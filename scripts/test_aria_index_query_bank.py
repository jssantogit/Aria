import sqlite3, unittest
from uuid import UUID
from aria_index_query_bank import page,verify_pages

class QueryTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:");self.db.row_factory=sqlite3.Row
        for n in ("bank","base","mbctx","dcctx"):self.db.execute("ATTACH DATABASE ':memory:' AS "+n)
        self.db.executescript("""
        CREATE TABLE bank.route(id,title,state,kind);
        CREATE TABLE bank.route_recording(route,recording,recording_mbid,direct_votes,prior_confirmed);
        CREATE TABLE base.disc_recording(id,mbid,title,credit_id,duration_ms);
        CREATE TABLE base.disc_credit(id,name);
        CREATE TABLE mbctx.route_recording_context(route,recording,tagged_official_groups,solo_artist,artist_evidence,artist_votes,artist_support,artist_sample,existing_recording_membership);
        CREATE TABLE dcctx.dc_route_candidate_context(route,artist_id,title_key,representative_release,overlap_status,likely_mb_recording);
        CREATE TABLE base.dc_candidate(artist_id,title_key,display_title,occurrences,min_duration,max_duration);
        CREATE TABLE base.dc_artist(id,name);
        INSERT INTO bank.route VALUES('rock','Rock','existing_source_mapping','editorial_route'),('pop','Pop','existing_source_mapping','editorial_route');
        INSERT INTO base.disc_credit VALUES(1,'Artist');
        INSERT INTO base.dc_artist VALUES(1,'DC Artist'),(2,'DC Artist 2');
        """)
        for i in range(1,31):
            u=UUID(int=i).bytes
            self.db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,1,123000)",(i,u,str(i)))
            if i<=23:self.db.execute("INSERT INTO bank.route_recording VALUES('rock',?,?,1,0)",(i,u))
        self.db.executemany("INSERT INTO mbctx.route_recording_context VALUES('rock',?,?,1,'artist_direct_positive',1,NULL,NULL,?)",[(1,1,1),(24,2,0),(25,0,0)])
        for a,t in [(1,"a"),(1,"b"),(1,"c"),(2,"a")]:
            self.db.execute("INSERT INTO base.dc_candidate VALUES(?,?,?,1,100,100)",(a,t,t))
            self.db.execute("INSERT INTO dcctx.dc_route_candidate_context VALUES('rock',?,?,10,'unlinked_native_key',NULL)",(a,t))
        self.m=dict(generation="pinned",components={"dcctx":{}})
    def tearDown(self):self.db.close()
    def test_no_cap_or_foreign_cursor(self):
        p=page(self.db,self.m,"rock","tracks",10)
        self.assertEqual(len(p["rows"]),10)
        for route,section,gen in [("pop","tracks","pinned"),("rock","related_releases","pinned"),("rock","tracks","new")]:
            with self.assertRaises(Exception):page(self.db,dict(self.m,generation=gen),route,section,10,p["next"])
        q=verify_pages(self.db,self.m,"rock","tracks",10,True)
        self.assertEqual((q["rows_checked"],q["pages_checked"],q["exhausted"]),(23,3,True))
        with self.assertRaises(Exception):page(self.db,self.m,"rock","tracks",101)
    def test_context_is_disjoint(self):
        p=page(self.db,self.m,"rock","related_releases")
        q=page(self.db,self.m,"rock","related_artists")
        self.assertEqual([x["title"] for x in p["rows"]],["24"])
        self.assertEqual([x["title"] for x in q["rows"]],["25"])
        self.assertNotEqual(p["rows"][0]["evidence"],q["rows"][0]["evidence"])
    def test_native_tuple_cursor(self):
        p=verify_pages(self.db,self.m,"rock","discogs_titles",2,True)
        self.assertEqual((p["rows_checked"],p["pages_checked"],p["exhausted"]),(4,2,True))
        row=page(self.db,self.m,"rock","discogs_titles",1)["rows"][0]
        self.assertEqual(row["identity"],{"namespace":"discogs_artist_title_key","artist_id":"1","title_key":"a"})
        self.assertIsNone(row["possible_mb_recording"])
if __name__=="__main__":unittest.main()

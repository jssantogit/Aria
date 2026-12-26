import sqlite3,unittest
from aria_fairygaze_full_baseline import SCHEMA,UPSERT,bandcamp_url,parsed_row,candidate_tables,source_summary
class FullBaselineTest(unittest.TestCase):
    def test_bandcamp_scope_and_missing_duration(self):
        self.assertIsNone(bandcamp_url("https://bandcamp.com.evil.test/track/song"))
        self.assertIsNone(bandcamp_url("https://a.bandcamp.com/album/album/track"))
        self.assertEqual(bandcamp_url("https://a.bandcamp.com/track/song?utm_source=ref"),("track","a.bandcamp.com","song"))
        r={"source":"bandcamp","track_url":"https://a.bandcamp.com/track/song","release_url":"https://a.bandcamp.com/album/record","artist_name":"Artist","title":"Song","album":"Album","track_id":"12","duration":""}
        row,status=parsed_row(r,"bandcamp");self.assertEqual(status,"valid_without_duration");self.assertEqual(row[5],-1);self.assertEqual(row[-1],"12")
        self.assertEqual(parsed_row(dict(r,release_url="https://b.bandcamp.com/album/record"),"bandcamp")[1],"different_release_host")
    def test_overlap_keeps_source_ids_and_ambiguous_candidates_separate(self):
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA)
        db.executescript("""ATTACH DATABASE ':memory:' AS mb; ATTACH DATABASE ':memory:' AS dc;
        CREATE TABLE mb.disc_credit(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE mb.disc_recording(id INTEGER PRIMARY KEY,mbid BLOB,title TEXT,duration_ms INTEGER,credit_id INTEGER,is_video INTEGER);
        CREATE TABLE mb.recording_provider_hint(mbid BLOB,apple_id TEXT);
        CREATE TABLE mb.verified_provider(kind TEXT,mbid BLOB,apple_id TEXT);
        CREATE TABLE dc.dc_artist(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE dc.dc_candidate(artist_id INTEGER,title_key TEXT,min_duration INTEGER,max_duration INTEGER);
        INSERT INTO mb.disc_credit VALUES(1,'Band');
        INSERT INTO mb.disc_recording VALUES(10,X'01','Song',180000,1,0),(11,X'02','Other',200000,1,0),(12,X'03','Other',201000,1,0),(13,X'04','Video',100000,1,1);
        INSERT INTO mb.recording_provider_hint VALUES(X'01','100');
        INSERT INTO dc.dc_artist VALUES(20,'Band'); INSERT INTO dc.dc_candidate VALUES(20,'song',180,180);
        """)
        db.executemany(UPSERT,[("applemusic","100","band","song","song",180000,"album","100"),
        ("applemusic","101","band","other","other",200000,"album","101"),
        ("applemusic","102","band","a","a",100000,"album","102"),
        ("applemusic","102","band","b","b",100000,"album","102"),
        ("bandcamp","x","band","new","new",180000,"album",""),
        ("bandcamp","y","band","song","song",180000,"album","")])
        candidate_tables(db)
        a=source_summary(db,"applemusic");b=source_summary(db,"bandcamp")
        self.assertEqual(a["keys_with_conflicting_metadata"],1)
        self.assertEqual(a["mb_unique_credit_title_duration_candidate"],1)
        self.assertEqual(a["mb_ambiguous_duration_candidates"],1)
        self.assertEqual(a["prior_direct_id_and_metadata_candidate_agreement"],1)
        self.assertEqual(b["duration_eligible_no_title_candidate_either"],1)
        self.assertEqual(b["both_title_candidates"],1)

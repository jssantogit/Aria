import sqlite3,unittest
from aria_index_source_consolidation import status,name_key,artist_coverage,identity_links,candidates
from aria_discogs_native_index import SCHEMA as DC_SCHEMA
class ConsolidationTest(unittest.TestCase):
    def test_status_never_equates_name_only(self):
        self.assertEqual(status("exact_source_artist_link",1,1),"likely_metadata_overlap")
        self.assertEqual(status("exact_source_artist_link",2,1),"possible_title_overlap")
        self.assertEqual(status("exact_source_artist_link",0,0),"linked_artist_new_title_candidate")
        self.assertEqual(status("unique_name_nomination",1,1),"name_nomination_possible_overlap")
        self.assertEqual(name_key("Artist (2)"),"artist")

    def test_canonical_credit_counts_and_artist_identity(self):
        db=sqlite3.connect(":memory:");db.executescript("""
        CREATE TABLE disc_artist(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL,name TEXT NOT NULL);
        CREATE TABLE disc_credit(id INTEGER PRIMARY KEY,expected_artists INTEGER NOT NULL);
        CREATE TABLE disc_credit_artist(artist INTEGER,credit INTEGER,position INTEGER);
        CREATE TABLE disc_recording(id INTEGER PRIMARY KEY,title TEXT,credit_id INTEGER,duration_ms INTEGER,is_video INTEGER);
        CREATE TABLE disc_group(id INTEGER PRIMARY KEY,credit_id INTEGER,primary_type INTEGER);
        CREATE TABLE disc_group_type(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE disc_group_recording(release_group INTEGER,recording INTEGER);
        INSERT INTO disc_artist VALUES(1,X'01','Band'),(2,X'02','Other'),(3,X'03','Unused'),(4,X'04','No Credit');
        INSERT INTO disc_credit VALUES(5,1),(6,2),(7,1);
        INSERT INTO disc_credit_artist VALUES(1,5,0),(1,6,0),(2,6,1),(3,7,0);
        INSERT INTO disc_recording VALUES(8,'Song',5,180000,0),(9,'Video',6,200000,1);
        INSERT INTO disc_group_type VALUES(1,'Album');
        INSERT INTO disc_group VALUES(10,6,1);
        INSERT INTO disc_group_recording VALUES(10,9);
        """)
        db.executescript(DC_SCHEMA)
        db.executescript("""
        INSERT INTO dc_artist VALUES(20,'Band'),(21,'Other');
        INSERT INTO dc_artist_bridge VALUES(20,X'01');
        INSERT INTO dc_candidate VALUES(20,'song','Song',1,'A1',1,2,180,180),(21,'video','Video',2,'A1',1,1,200,200);
        """)
        counts=artist_coverage(db)
        self.assertEqual(counts["artists_with_recordings"],2)
        self.assertEqual(counts["artists_with_non_video_recordings"],1)
        self.assertEqual(counts["artists_with_official_groups_containing_recordings"],2)
        self.assertEqual(counts["artists_without_recording_or_group"],2)
        identity_links(db);candidates(db)
        self.assertEqual(db.execute("SELECT status FROM dc_candidate_overlap ORDER BY artist_id").fetchall(),[("likely_metadata_overlap",),("name_nomination_no_title",)])

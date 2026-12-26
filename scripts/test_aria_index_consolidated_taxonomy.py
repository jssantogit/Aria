import sqlite3,unittest,uuid
from aria_index_consolidated_taxonomy import project
from aria_index_wikidata_taxonomy import SCHEMA as WD
class ConsolidatedTaxonomyTest(unittest.TestCase):
    def test_source_parent_never_becomes_editorial_parent_or_recording_grant(self):
        db=sqlite3.connect(":memory:")
        db.execute("ATTACH DATABASE ':memory:' AS base")
        db.execute("ATTACH DATABASE ':memory:' AS wd")
        db.executescript("""
        CREATE TABLE base.full_genre(id INTEGER,mbid BLOB,tag TEXT);
        CREATE TABLE base.global_direct_genre(entity TEXT,entity_id INTEGER,genre INTEGER,votes INTEGER);
        CREATE TABLE base.disc_recording(id INTEGER,is_video INTEGER);
        CREATE TABLE base.full_recording_genre(genre INTEGER,recording INTEGER);
        CREATE TABLE base.inferred_artist_genre(genre_id INTEGER,classification TEXT);
        CREATE TABLE base.dc_release(genres TEXT,styles TEXT);
        """)
        # Create the same WD schema in its attached namespace.
        db.executescript(WD.replace("CREATE TABLE ","CREATE TABLE wd."))
        mbid=uuid.UUID("f0b0aa5f-ed81-456b-85ab-492002a29eeb")
        db.execute("INSERT INTO base.full_genre VALUES(1,?,'power metal')",(mbid.bytes,))
        db.executescript("""
        INSERT INTO base.global_direct_genre VALUES('recording',1,1,3),('recording',2,1,1),('artist',1,1,-1);
        INSERT INTO base.disc_recording VALUES(1,0),(2,1);
        INSERT INTO base.full_recording_genre VALUES(1,1);
        INSERT INTO base.inferred_artist_genre VALUES(1,'predominant_inferred');
        INSERT INTO base.dc_release VALUES('["Rock"]','["Power Metal","Power Metal"]'),('["Rock"]','["Power Metal"]');
        INSERT INTO wd.wd_taxon_label VALUES('Q1','label','en','Power Metal');
        INSERT INTO wd.wd_taxon_edge VALUES('Q1','P279','Q2'),('Q1','P31','Q3'),('Q2','P279','Q1');
        INSERT INTO wd.wd_taxon_cycle VALUES('Q1','Q2'),('Q2','Q1');
        """)
        db.execute("INSERT INTO wd.wd_taxon_external VALUES('Q1','P8052',?)",(str(mbid),))
        routes=[dict(route="metal",title="Metal",parent=None),dict(route="power metal",title="Power Metal",parent="metal")]
        counts,detail=project(db,routes,{})
        self.assertEqual(counts["new_genre_grants"],0)
        self.assertEqual(counts["editorial_mapped"],1)
        self.assertEqual(counts["discogs_release_rows_accounted"],2)
        self.assertEqual(detail[1]["coverage"]["direct_positive_nonvideo_recording"],1)
        self.assertEqual(detail[1]["coverage"]["direct_negative_artist"],1)
        self.assertEqual(db.execute("SELECT count FROM tax_coverage WHERE namespace='discogs_style' AND id='Power Metal'").fetchone()[0],2)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='editorial_parent'").fetchone()[0],1)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='source_parent' AND state='quarantined_cycle'").fetchone()[0],2)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='source_instance_of'").fetchone()[0],1)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='lexical_candidate' AND state LIKE '%review%'").fetchone()[0],3)

import sqlite3,unittest,uuid
from aria_index_anchored_upc import audit,credit_evidence,title_evidence
class AnchoredUpcTest(unittest.TestCase):
    def test_same_identity_alias_with_credit_and_isrc_boundaries(self):
        artist=str(uuid.UUID(int=1));recording=str(uuid.UUID(int=2));edition=str(uuid.UUID(int=3))
        db=sqlite3.connect(":memory:");db.execute("ATTACH DATABASE ':memory:' AS mb");db.execute("ATTACH DATABASE ':memory:' AS al")
        db.executescript("""
        CREATE TABLE ams_source_edition(id INTEGER,mbid BLOB,release_group INTEGER,title TEXT,credit_id INTEGER,gtin TEXT);
        CREATE TABLE ams_source_edition_track(edition_id INTEGER,disc_position INTEGER,track_position INTEGER,title TEXT,credit_id INTEGER,duration_ms INTEGER,recording INTEGER);
        CREATE TABLE ams_source_unique_isrc(isrc TEXT,recording INTEGER);
        CREATE TABLE mb.disc_artist(id INTEGER,mbid BLOB);
        CREATE TABLE mb.disc_credit(id INTEGER,name TEXT,expected_artists INTEGER);
        CREATE TABLE mb.disc_credit_artist(credit INTEGER,artist INTEGER,position INTEGER);
        CREATE TABLE mb.disc_group(id INTEGER,title TEXT);
        CREATE TABLE mb.disc_recording(id INTEGER,mbid BLOB,title TEXT,is_video INTEGER);
        CREATE TABLE mb.disc_isrc(recording INTEGER,isrc TEXT);
        CREATE TABLE al.mb_explicit_alias(kind TEXT,entity_id INTEGER,name TEXT,alias_type INTEGER,ended INTEGER);
        CREATE TABLE al.mb_alias_type(kind TEXT,id INTEGER,name TEXT);
        CREATE TABLE al.mb_recording_edition_title(recording INTEGER,title TEXT,track_credit INTEGER);
        INSERT INTO mb.disc_credit VALUES(1,'Artist',1);
        INSERT INTO mb.disc_credit_artist VALUES(1,1,0);
        INSERT INTO mb.disc_group VALUES(2,'Album');
        INSERT INTO ams_source_edition_track VALUES(1,1,1,'Song',1,100000,1);
        INSERT INTO al.mb_alias_type VALUES('recording',1,'Recording name'),('release_group',1,'Release group name'),('recording',2,'Search hint');
        INSERT INTO al.mb_explicit_alias VALUES('release_group',2,'Album alternate',1,0),('recording',1,'Song alternate',1,0),('recording',1,'Bad hint',2,0),('recording',1,'Retired name',1,1);
        """)
        db.execute("INSERT INTO ams_source_edition VALUES(1,?,2,'Album',1,'00036000291452')",(uuid.UUID(edition).bytes,))
        db.execute("INSERT INTO mb.disc_artist VALUES(1,?)",(uuid.UUID(artist).bytes,))
        db.execute("INSERT INTO mb.disc_recording VALUES(1,?,'Song',0)",(uuid.UUID(recording).bytes,))
        t=dict(apple_id="200",disc=1,pos=1,title="Song alternate",credit="Artist",duration=100100,isrc="",native_artist_ids=["100"],verified_artist_mbids=[artist])
        a=dict(album_id="300",owner_mbid=artist,gtin="00036000291452",title="Album alternate",credit="Artist",status="complete_anchored_tracklist",track_count=1,tracks=[t])
        result=audit(db,[a])
        self.assertEqual(result["counts"]["strict_baseline_editions"],0)
        self.assertEqual(result["counts"]["track_statuses"],{"anchored_edition_context_without_unique_isrc":1})
        self.assertEqual(result["tracks"][0]["title_evidence"],"typed_identity_alias")
        db.execute("INSERT INTO ams_source_unique_isrc VALUES('USAAA1234567',1)")
        db.execute("INSERT INTO mb.disc_isrc VALUES(1,'USAAA1234567')")
        self.assertEqual(audit(db,[a])["counts"]["candidate_rejection_fields"],{"track_unique_isrc_mismatch":1})
        t["isrc"]="USAAA1234567"
        self.assertEqual(audit(db,[a])["counts"]["track_statuses"],{"unique_isrc_and_anchored_edition":1})
        t["title"]="Bad hint"
        self.assertEqual(audit(db,[a])["counts"]["candidate_rejection_fields"],{"track_title_mismatch":1})
        t["title"]="Retired name"
        self.assertEqual(audit(db,[a])["counts"]["candidate_rejection_fields"],{"track_title_mismatch":1})
        self.assertIsNone(credit_evidence("Artist",[artist],"Artist",["100"],[str(uuid.UUID(int=99))]))

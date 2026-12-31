import sqlite3,unittest
from aria_index_recording_aliases import title_key,read_explicit,SCHEMA,SCRATCH,UPSERT
class AliasContracts(unittest.TestCase):
    def test_unicode_and_version_text(self):
        self.assertEqual(title_key("Ｈｅｌｌｏ！"),"hello")
        self.assertEqual(title_key("Ditto (Live)"),"ditto live")
        self.assertNotEqual(title_key("Ditto (Live)"),title_key("Ditto"))
        self.assertNotEqual(title_key("かな"),title_key("がな"))
        self.assertNotEqual(title_key("Café"),title_key("Cafe"))
    def test_explicit_aliases_scoped_to_source_recording(self):
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA)
        row=lambda aid,r:("\t".join([str(aid),str(r),"Same title","en","0","2026-01-01","1","Same title","\\N","\\N","\\N","\\N","\\N","\\N","t","f"])+"\n").encode()
        read_explicit(db,[row(1,5),row(2,6)],"recording")
        self.assertEqual(db.execute("SELECT entity_id FROM mb_explicit_alias WHERE title_key='same title' ORDER BY entity_id").fetchall(),[(5,),(6,)])
        self.assertEqual(db.execute("SELECT locale,primary_locale,ended FROM mb_explicit_alias WHERE alias_id=1").fetchone(),("en",1,0))
    def test_edition_observations_do_not_merge_distinct_recordings(self):
        db=sqlite3.connect(":memory:");db.executescript(SCRATCH)
        db.executemany(UPSERT,[(5,"Alternative",9,20,40),(5,"Alternative",9,21,30),(6,"Alternative",9,21,31)])
        self.assertEqual(db.execute("SELECT recording,occurrences,rep_release,rep_track FROM scratch_track_title ORDER BY recording").fetchall(),[(5,2,21,30),(6,1,21,31)])

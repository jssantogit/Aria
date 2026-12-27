import io,sqlite3,unittest
from aria_discogs_release_format_evidence import explicit_forms,scan,SCHEMA
class DiscogsFormatEvidenceTest(unittest.TestCase):
    def test_positive_controlled_labels_not_title_or_remaster_inference(self):
        self.assertEqual(explicit_forms('["Album","Reissue","Remastered"]'),{"reissue","remastered"})
        self.assertEqual(explicit_forms("Remaster of Reissue"),set())
        self.assertEqual(explicit_forms("Limited Edition"),set())
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA)
        raw='releases_release_id,format_descriptions_description,releases_release_title,releases_release_master_id,releases_release_master_id_is_main_release\n1,"[""Reissue"",""Compilation""]",A,10,false\n2,Remastered,Reissue,10,false\n3,Album,Live,10,true\n'
        self.assertEqual(scan(io.StringIO(raw),db),3)
        self.assertEqual(db.execute("SELECT release_id,form FROM release_format ORDER BY release_id,form").fetchall(),[(1,"compilation"),(1,"reissue"),(2,"remastered")])
        db.close()

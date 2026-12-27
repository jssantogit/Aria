import sqlite3,tempfile,unittest
from pathlib import Path
from aria_index_ams_global_identity_plan import SCHEMA
from aria_index_recording_album_artwork_hints import build
class RecordingAlbumHintsTest(unittest.TestCase):
    def test_exact_edition_and_credit_no_ambiguous_barcode(self):
        with tempfile.TemporaryDirectory() as td:
            p=Path(td)/"plan.sqlite"
            with sqlite3.connect(p) as s:
                s.executescript(SCHEMA)
                for id,group,code,credit in [(1,1,"00036000291452",7),(2,2,"00036000291469",7),(3,2,"00036000291469",7),(4,3,"00036000291476",8),(5,4,"00036000291483",7)]:
                    s.execute("INSERT INTO ams_source_edition VALUES(?,?,?,?,?,?,?,?)",(id,id.to_bytes(16,"big"),group,"Album "+str(id),credit,1,code,code))
                s.executemany("INSERT INTO ams_source_gtin_status VALUES(?,?,?)",[("00036000291452",1,1),("00036000291469",2,1),("00036000291476",1,1),("00036000291483",1,1)])
                for eid,rid,credit,tr in [(1,10,7,1),(5,10,7,2),(2,11,7,3),(4,12,7,4),(5,13,7,5),(1,10,7,6)]:
                    s.execute("INSERT INTO ams_source_edition_track VALUES(?,?,?,?,?,?,?,?,?,?)",(eid,eid,1,tr,tr,rid,str(tr),"Track",credit,1000))
                s.execute("INSERT INTO ams_source_unique_isrc_preferred VALUES(?,?)",(13,"USABC2612345"))
            db=sqlite3.connect(":memory:");db.execute("ATTACH DATABASE ? AS plan",(str(p),))
            out=Path(td)/"out.sqlite";stats=build(db,out)
            self.assertEqual(stats["recordings"],2);self.assertEqual(stats["without_globally_unique_isrc"],1)
            with sqlite3.connect(out) as v:
                self.assertEqual(v.execute("SELECT * FROM recording_album_hint ORDER BY recording").fetchall(),[(10,1),(13,5)])
                self.assertEqual(v.execute("SELECT edition FROM edition_hint ORDER BY edition").fetchall(),[(1,),(5,)])
            db.close()
if __name__=="__main__":unittest.main()

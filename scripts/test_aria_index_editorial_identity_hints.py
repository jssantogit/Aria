import sqlite3,tempfile,unittest
from pathlib import Path
from uuid import UUID
from aria_index_editorial_identity_hints import build
class CompactHintsTest(unittest.TestCase):
    def test_bounded_positive_hints_exclude_cross_group_barcodes(self):
        with tempfile.TemporaryDirectory() as root:
            plan=Path(root)/"plan.sqlite";out=Path(root)/"hints.sqlite"
            with sqlite3.connect(plan) as db:
                db.executescript("""
                  CREATE TABLE ams_source_unique_isrc(isrc TEXT,recording INTEGER);
                  CREATE TABLE ams_source_edition(id INTEGER,mbid BLOB,release_group INTEGER,title TEXT,credit_id INTEGER,barcode_raw TEXT,gtin TEXT);
                  CREATE TABLE ams_source_gtin_status(gtin TEXT,editions INTEGER,release_groups INTEGER);
                """)
                db.executemany("INSERT INTO ams_source_unique_isrc VALUES(?,?)",[(f'USABC260000{i}',1) for i in range(6)]+[("USABC2600099",2)])
                rows=[(i,UUID(int=i).bytes,1,"Title",7,str(i),str(i)) for i in range(1,6)]
                rows += [(6,UUID(int=6).bytes,2,"Other",8,"5","5"),(7,UUID(int=7).bytes,1,"Title",7,"1","1")]
                db.executemany("INSERT INTO ams_source_edition VALUES(?,?,?,?,?,?,?)",rows)
                db.executemany("INSERT INTO ams_source_gtin_status VALUES(?,?,?)",[("1",2,1),("2",1,1),("3",1,1),("4",1,1),("5",2,2)])
            source=sqlite3.connect(":memory:");source.execute("ATTACH DATABASE ? AS plan",(str(plan),))
            counts=build(source,out)
            self.assertEqual(counts["recording_hints"],5)
            self.assertEqual(counts["group_hints"],3)
            with sqlite3.connect(out) as db:
                self.assertEqual([r[0] for r in db.execute("SELECT gtin FROM group_hint ORDER BY gtin")],["1","2","3"])
                self.assertEqual(db.execute("SELECT edition_mbid FROM group_hint WHERE gtin='1'").fetchone()[0],UUID(int=1).bytes)
            source.close()

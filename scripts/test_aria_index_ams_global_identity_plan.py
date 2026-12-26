import sqlite3,unittest
from aria_index_ams_global_identity_plan import gtin,isrc_plan,SCHEMA
class GlobalIdentityPlanTest(unittest.TestCase):
    def test_gtin_validation_and_leading_zero(self):
        self.assertEqual(gtin("036000291452"),"00036000291452")
        self.assertEqual(gtin("0 36000 29145 2"),"00036000291452")
        self.assertEqual(gtin("00036000291452"),"00036000291452")
        self.assertIsNone(gtin("036000291453"))
        self.assertIsNone(gtin("000000000000"))
    def test_global_isrc_conflicts_do_not_enter_plan(self):
        db=sqlite3.connect(":memory:")
        db.executescript(SCHEMA)
        db.execute("ATTACH DATABASE ':memory:' AS mb")
        db.executescript("CREATE TABLE mb.disc_isrc(recording INTEGER,isrc TEXT,PRIMARY KEY(recording,isrc)); INSERT INTO mb.disc_isrc VALUES(1,'A'),(2,'A'),(1,'B'),(1,'C'),(3,'D');")
        isrc_plan(db)
        self.assertEqual(db.execute("SELECT * FROM ams_source_unique_isrc ORDER BY isrc").fetchall(),[("B",1),("C",1),("D",3)])
        self.assertEqual(db.execute("SELECT * FROM ams_source_unique_isrc_preferred ORDER BY recording").fetchall(),[(1,"B"),(3,"D")])

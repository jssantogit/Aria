import sqlite3,unittest
from aria_index_discography import SCHEMA,add_credits
class DiscographyTest(unittest.TestCase):
    def test_seed_credit_is_not_recursive(self):
        db=sqlite3.connect(":memory:")
        db.executescript(SCHEMA)
        db.execute("INSERT INTO disc_seed VALUES(1,?,'expanded_catalog')",(bytes(16),))
        db.executemany("INSERT INTO raw_credit_artist VALUES(?,?,?,?,?)",[(10,0,1,"Seed"," & "),(10,1,2,"Guest",""),(20,0,2,"Guest","")])
        self.assertEqual(add_credits(db),{10})
        db.executemany("INSERT INTO disc_credit_artist VALUES(?,?,?,?,?)",[(10,0,1,"Seed"," & "),(10,1,2,"Guest",""),(20,0,2,"Guest","")])
        db.executemany("INSERT INTO disc_recording VALUES(?,?,?,?,?,?)",[(100,b'a',"Direct",10,1,1),(200,b'b',"Guest",20,1,0)])
        db.execute("INSERT INTO disc_group_recording VALUES(1,200)")
        self.assertEqual(db.execute("SELECT * FROM disc_artist_recordings").fetchall(),[(1,100)])
        self.assertEqual(db.execute("SELECT * FROM disc_group_recording").fetchall(),[(1,200)])

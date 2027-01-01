import unittest
from aria_artist_signals import match, overlay, rank, linked, ams_isrc_recovery
from uuid import UUID
import sqlite3


class ArtistSignals(unittest.TestCase):
    def test_rank(self):
        self.assertEqual(rank(dict(position=1,size=10)), 1)
        self.assertEqual(rank(dict(position=10,size=10)), 0)
        for p,n in [(0,10),(2,1),(3,2),(True,2)]:
            with self.assertRaises(ValueError):
                rank(dict(position=p,size=n))

    def test_separate_source_votes(self):
        rows=[dict(rid="r",ams=0,ytm=None,spotify=2)]
        trial=overlay(rows,{"r":{"ams":1,"ytm":0}},{"r":{"ytm":1,"spotify":8}})
        self.assertEqual(trial,[dict(rid="r",ams=0,ytm=1,spotify=2)])
        self.assertIsNone(rows[0]["ytm"])

    def test_metadata_and_credit(self):
        ref=dict(title="A",duration=50000,artist="a",spotify=None)
        item=dict(id="x",artist="y",provider="ams",title="a",duration=50000,position=1,size=5)
        def run(items):
            return match(dict(rows=[dict(item,provider="spotify",plays=0)],artist_rows=items),
                         {"r":ref},{"ams":{"y":"a"}},{"ams":{"x":"r"},"spotify":{"x":"r"}})["r"]
        self.assertEqual(run([item]),{"ams":1,"spotify":0})
        for bad in [[item,item],[dict(item,artist="wrong")],[dict(item,duration=52001)],[dict(item,title="B")]]:
            self.assertEqual(run(bad),{"spotify":0})

    def test_ambiguous_links(self):
        db=sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("CREATE TABLE candidate_links(kind,mbid,provider,native_id)")
        db.executemany("INSERT INTO candidate_links VALUES('artist',?,'ams','x')",[("a",),("b",)])
        self.assertEqual(linked(db,"artist",["a","b"],["ams"]),{"ams":{}})

    def test_global_isrc_recovery(self):
        db=sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("ATTACH DATABASE ':memory:' AS base")
        db.execute("CREATE TABLE base.disc_isrc(recording,isrc)")
        db.execute("CREATE TABLE base.disc_recording(id,mbid,is_video)")
        db.execute("CREATE TABLE candidate_links(kind,mbid,provider,native_id)")
        rid=str(UUID(int=1))
        db.execute("INSERT INTO base.disc_recording VALUES(1,?,0)",(UUID(rid).bytes,))
        db.execute("INSERT INTO base.disc_isrc VALUES(1,'USABC2600001')")
        ref={rid:dict(title="Song",credit="Artist",duration=180000,artist="a")}
        row=dict(provider="ams",id="native",artist="x",title="Song",credit="Artist",duration=180000,isrc="USABC2600001")
        def recover(r):
            return ams_isrc_recovery(db,db,ref,{"ams":{"x":"a"}},{},[r])
        self.assertEqual(recover(row),{"native":rid})
        for bad in (dict(row,duration=183000),dict(row,credit="Other"),dict(row,title="Song (Live)"),dict(row,artist="wrong")):
            self.assertEqual(recover(bad),{})
        db.execute("INSERT INTO candidate_links VALUES('recording','other','ams','native')")
        self.assertEqual(recover(row),{})
        db.execute("DELETE FROM candidate_links")
        db.execute("INSERT INTO base.disc_isrc VALUES(2,'USABC2600001')")
        self.assertEqual(recover(row),{})

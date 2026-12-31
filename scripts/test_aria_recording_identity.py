import sqlite3
import unittest
from aria_chart_queue import chart_index, queue, validate
from aria_recording_identity import agrees, duration_matches, isrc, owners_by_isrc
from aria_period_crosswalk import corroborates


class IdentityContracts(unittest.TestCase):
    def test_collision_before_filters(self):
        db = sqlite3.connect(":memory:")
        db.execute("ATTACH ':memory:' AS base")
        db.execute("CREATE TABLE base.disc_isrc(recording, isrc)")
        db.executemany("INSERT INTO base.disc_isrc VALUES (?, ?)",
                       [(1, "JPABC2100001"), (2, "JPABC2100001"), (2, "JPABC2100001")])
        db.setlimit(sqlite3.SQLITE_LIMIT_VARIABLE_NUMBER, 10)
        codes = ["JP-ABC-21-00001"] + [f"DEAAA20{i:05d}" for i in range(2000)]
        self.assertEqual(owners_by_isrc(db, codes), {"JPABC2100001": {1, 2}})
        self.assertEqual(owners_by_isrc(db, []), {})
        self.assertIsNone(isrc("JPABC21-0000-1"))
        db.close()

    def test_recording_contract(self):
        x = dict(title="밤",credit="가수",duration_ms=180000,is_video=0)
        for ms in [None, -1, True, 0, "180000", 182001]:
            self.assertFalse(duration_matches(180000, ms))
        for y in [dict(x,title="밤 (Live)"),dict(x,credit="Guest"),dict(x,duration_ms=182001)]:
            self.assertFalse(agrees(x,y))
            self.assertFalse(corroborates(x,y))
        self.assertFalse(corroborates(x,dict(x,is_video=1)))
        self.assertTrue(corroborates(x,dict(x,duration_ms=182000)))

    def test_dynamic_queue(self):
        chart = [dict(market=m,id="42") for m in ("mx","za","de")]
        rows = [dict(market=m,providers={"ams":"42"},status="unconfirmed") for m in ("za","de")]
        self.assertEqual(queue(chart,dict(rows=rows)),chart[1:])
        self.assertEqual(queue(chart,dict(rows=[])),[])
        validate([],[])
        for bad in [rows+rows, [dict(rows[0],market="xx")]]:
            with self.assertRaises(ValueError):
                queue(chart,dict(rows=bad))
        with self.assertRaises(ValueError):
            chart_index(chart+chart)
        answers = [dict(market=x["market"],ams=x["id"],provider=p)
                   for x in chart for p in ("spotify","youtube_music")]
        validate(chart,answers[::-1])
        for bad in [answers[:-1], answers[:-1]+answers[:1], answers+answers]:
            with self.assertRaises(ValueError):
                validate(chart,bad)


if __name__ == "__main__":
    unittest.main()

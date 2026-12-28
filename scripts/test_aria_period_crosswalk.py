import sqlite3,unittest
from uuid import UUID
from aria_period_crosswalk import reconcile
class CrosswalkTest(unittest.TestCase):
    def test_exact_period_reconciliation(self):
        d=sqlite3.connect(":memory:");d.row_factory=sqlite3.Row
        d.execute("ATTACH ':memory:' AS base");d.execute("ATTACH ':memory:' AS datebank")
        d.executescript("""CREATE TABLE base.disc_credit(id,name);
        CREATE TABLE base.disc_recording(id,mbid,title,credit_id,duration_ms,is_video);
        CREATE TABLE base.disc_isrc(recording,isrc);
        CREATE TABLE datebank.recording_year(recording,mbid,year);
        INSERT INTO base.disc_credit VALUES(1,'Artist'),(2,'Different');""")
        for i,title,credit,ms,video,year in [(1,"Song",1,180000,0,1995),(2,"Song (Live)",1,180000,0,1995),(3,"Song",2,180000,0,1995),(4,"Other",1,181000,0,2001),(5,"Video",1,180000,1,1995),(6,"Double",1,180000,0,1995),(7,"Double",1,180000,0,1995)]:
            d.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,?,?)",(i,UUID(int=i).bytes,title,credit,ms,video))
            d.execute("INSERT INTO datebank.recording_year VALUES(?,?,?)",(i,UUID(int=i).bytes,year))
        d.executemany("INSERT INTO base.disc_isrc VALUES(?,?)",[(1,"USABC9500001"),(6,"USABC9500006"),(7,"USABC9500006")])
        def o(title="Song",**extra):
            return dict(dict(provider="ams",kind="retrospective_editorial",verified_source=True,native_id="native",source_id="source",credit="artist",title=title,duration_ms=180500,period_start=1990,period_end=1999),**extra)
        c,v,s=reconcile(d,[o(isrc="USABC9500001"),o(provider="spotify"),o("Song (Live)",isrc="USABC9500001"),o("Double",isrc="USABC9500006"),o("Double"),o("Other"),o("Video"),o(verified_source=False)])
        self.assertEqual(len(c),1);self.assertEqual(len(v),2);self.assertEqual(s["ams"]["divergent_isrc"],1);self.assertEqual(s["ams"]["ambiguous_isrc"],1);self.assertEqual(s["ams"]["ambiguous_title_duration"],1);self.assertEqual(s["ams"]["outside_period"],1);self.assertEqual(s["ams"]["unmatched"],1);self.assertEqual(s["ams"]["invalid_metadata"],1)
if __name__=="__main__":unittest.main()

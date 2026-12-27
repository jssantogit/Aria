import datetime as dt,tempfile,unittest
from pathlib import Path
from aria_index_editorial_order import ordered_rows,release_shelves,EDITORIAL_ORDER
def row(i,v=1,credit="A",day=1,month=12,year=2026,**extra):
    return dict(identity={"namespace":"musicbrainz_release_group","id":str(i)},title="Work "+str(i),credit=credit,direct_votes=v,first_year=year,first_month=month,first_day=day,**extra)
class EditorialOrderTest(unittest.TestCase):
    def test_thirteen_roles(self):
        self.assertEqual(len(EDITORIAL_ORDER),13);self.assertEqual(EDITORIAL_ORDER[-1],"subgenres")
        self.assertNotIn("other_releases",EDITORIAL_ORDER)
    def test_release_roles(self):
        self.assertEqual(release_shelves("Album",["Live","Compilation"]),("compilations","live"))
        self.assertEqual(release_shelves("Album",["Remix"]),("remixes",))
        self.assertEqual(release_shelves("Album",[]),("albums",))
        self.assertEqual(release_shelves("EP",[]),("singles_eps",))
        self.assertEqual(release_shelves("Album",["Soundtrack"]),("albums",))
        self.assertEqual(release_shelves(None,[]),())
    def test_complete_order_diverse_and_stable(self):
        rows=[row(i,100-i if i<100 else 1,credit="A" if i<30 else "B"+str(i)) for i in range(2050)]
        with tempfile.TemporaryDirectory() as d:
            got=list(ordered_rows(rows,Path(d)))
            repeat=list(ordered_rows(reversed(rows),Path(d)))
        self.assertEqual(got,repeat)
        self.assertEqual(len(got),2050)
        self.assertEqual({r["identity"]["id"] for r in got},{str(i) for i in range(2050)})
        self.assertEqual(sum(r["credit"]=="A" for r in got[:20]),2)
    def test_accurate_launch_order_and_no_partial_or_future(self):
        rows=[row(1,100,day=1),row(2,1,day=12),row(3,day=28),row(4,day=None),row(5,year=2020)]
        with tempfile.TemporaryDirectory() as d:
            got=list(ordered_rows(rows,Path(d),launch=True,as_of=dt.date(2026,12,27)))
        self.assertEqual([r["identity"]["id"] for r in got],["2","1"])

    def test_diversity_never_promotes_provisional_over_direct(self):
        rows=[row(i,100-i,credit="A") for i in range(30)]
        rows += [row(i,0,credit="Other "+str(i),inference_class="provisional") for i in range(30,60)]
        with tempfile.TemporaryDirectory() as d:
            got=list(ordered_rows(rows,Path(d)))
        self.assertEqual([r["direct_votes"]>0 for r in got],[True]*30+[False]*30)
        self.assertEqual(len({r["identity"]["id"] for r in got}),60)
    def test_diversity_across_second_and_later_pages(self):
        rows=[row(i,1000-i,credit="Artist "+str(i%16)) for i in range(128)]
        with tempfile.TemporaryDirectory() as d:
            got=list(ordered_rows(rows,Path(d)))
        for start in (0,20,40,60,80,100):
            self.assertGreaterEqual(len({r["credit"] for r in got[start:start+20]}),8)

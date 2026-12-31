import tempfile,unittest
from pathlib import Path
from uuid import UUID
from aria_index_static_lookup import project_lookup,exact_rows,title_candidates
from aria_source_index import read
from test_aria_index_title_lookup import TitleLookupTest
class StaticLookupTest(unittest.TestCase):
    def test_prefix_bucket_and_exact_credit(self):
        f=TitleLookupTest();f.setUp()
        try:
            d=f.db
            d.execute("ATTACH DATABASE ':memory:' AS editions")
            d.executescript("CREATE TABLE base.disc_group(id INTEGER PRIMARY KEY,mbid BLOB);CREATE TABLE editions.edition(id INTEGER PRIMARY KEY,mbid BLOB);")
            d.execute("INSERT INTO base.disc_group VALUES(11,?)",(UUID(int=21).bytes,))
            d.execute("INSERT INTO editions.edition VALUES(51,?)",(UUID(int=52).bytes,))
            # More than one page for a single title, including wrong artists.
            for i in range(10,130):
                d.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?,120000,0)",(i,UUID(int=i+1000).bytes,"Get Up",2))
                d.execute("INSERT INTO search.recording_search VALUES(?,?)",(i,"get up"))
            m=dict(generation="a"*64,components={k:{} for k in ("base","aliases","editions")})
            with tempfile.TemporaryDirectory() as td:
                out=Path(td)/"out";p=project_lookup(d,m,"b"*64,{},out);root=read(out/"catalog-root-v2.json")
                self.assertEqual(len(list(exact_rows(out,root,"title","get up"))),124)
                for title in ("Get Up","NewJeans NewJeans Get Up"):
                    self.assertEqual(len(title_candidates(out,root,f.aid,"NewJeans",title)),2)
                ptr=list(exact_rows(out,root,"musicbrainz_recording",str(UUID(int=5))))[0]
                self.assertEqual((ptr["catalog_route"],ptr["catalog_page"],ptr["catalog_row"]),("catalog/videos",0,0))
                ptr=list(exact_rows(out,root,"musicbrainz_recording",str(UUID(int=6))))[0]
                self.assertEqual(ptr["catalog_row"],4)
                self.assertEqual(p["section_totals"]["musicbrainz_recording"],126)
                self.assertEqual(len(list(exact_rows(out,root,"name","newjeans"))),2)
                self.assertEqual(len(list(exact_rows(out,root,"name","뉴진스"))),1)
        finally:f.tearDown()
if __name__=="__main__":unittest.main()

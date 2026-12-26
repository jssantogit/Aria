import tempfile,unittest
from pathlib import Path
from aria_index_static_v2 import build,get_page,PAGE
from aria_index_paged_catalog import load_ref
GEN="a"*64
def rows(n):
    for i in range(n):yield dict(identity=dict(namespace="musicbrainz_recording",id=str(i)),title="Example "+str(i))
class StaticTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)/"out"
    def tearDown(self):self.tmp.cleanup()
    def test_many_routes_and_deep_pages(self):
        # Deliberately force hierarchy depth along both route and page dimensions.
        contents=[("catalog/recordings",rows(2051))]+[(f"artist/{i:04d}/tracks",rows(i%3+1)) for i in range(100,0,-1)]
        r=build(self.root,GEN,contents,{},pack_limit=20000,fanout=3)
        self.assertEqual(r["route_count"],101)
        n=0;cursor=None
        while True:
            p=get_page(self.root,r,"catalog/recordings",cursor)
            self.assertEqual([x["identity"]["id"] for x in p["rows"]],[str(i) for i in range(n,n+len(p["rows"]))]);n+=len(p["rows"]);cursor=p["next"]
            if cursor is None:break
        self.assertEqual(n,2051)
        self.assertEqual(len(get_page(self.root,r,"artist/0100/tracks")["rows"]),2)
        self.assertEqual(get_page(self.root,r,"artist/9999/tracks")["rows"],[])
        self.assertGreater(len(r["assets"]),1)
    def test_stale_cross_scope_and_corruption(self):
        r=build(self.root,GEN,[("catalog/recordings",rows(101))],{},fanout=2)
        p=get_page(self.root,r,"catalog/recordings")
        for root,route in [(dict(r,generation="b"*64),"catalog/recordings"),(r,"catalog/videos")]:
            with self.assertRaises(ValueError):get_page(self.root,root,route,p["next"])
        pointer=r["directory"]["ref"];f=self.root/pointer["asset"]
        with f.open("r+b") as h:h.seek(pointer["offset"]);v=h.read(1);h.seek(pointer["offset"]);h.write(bytes([v[0]^1]))
        with self.assertRaises(ValueError):get_page(self.root,r,"catalog/recordings")
if __name__=="__main__":unittest.main()

import tempfile,unittest,json
from pathlib import Path
from aria_index_static_v2 import build,get_page
from aria_index_paged_catalog import sha
from aria_authorial_composition import compose,authorial_route,ROOT
class CompositionTest(unittest.TestCase):
    def test_rebases_overlay_without_copying_base_and_keeps_strict_routes(self):
        with tempfile.TemporaryDirectory() as td:
            p=Path(td);gen="a"*64;meta=dict(family="genre")
            def rows(n):return [dict(identity=dict(namespace="test",id=str(i)),title=str(i)) for i in range(n)]
            base=build(p/"base",gen,[("genre/a/tracks",rows(53))],meta)
            bank=build(p/"bank",gen,[("genre/a/aria_editorial_playlists",rows(56))],meta)
            out=p/"out";receipt=compose("genre",base,sha((p/"base"/ROOT).read_bytes()),bank,p/"bank",out,"b"*64)
            root=json.loads((out/ROOT).read_bytes())
            self.assertEqual(root["directory"],base["directory"]);self.assertEqual(root["route_count"],2)
            self.assertEqual(root["provenance"]["authorial_revision"]["sha256"],"b"*64)
            self.assertFalse(set(base["assets"])&set(receipt["new_packs"]))
            overlay=dict(root,directory=root["authorial_directory"])
            self.assertEqual(get_page(out,overlay,"genre/a/aria_editorial_playlists")["rows"],rows(50))
            self.assertFalse(authorial_route("genre","genre/a/tracks"))
            self.assertFalse(authorial_route("lookup","catalog/aria_editorial_playlists"))
            bad=build(p/"bad",gen,[("genre/a/tracks",rows(5))],meta)
            with self.assertRaises(Exception):compose("genre",base,"a"*64,bad,p/"bad",p/"badout","b"*64)
if __name__=="__main__":unittest.main()

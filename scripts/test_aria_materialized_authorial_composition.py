import tempfile,unittest
from pathlib import Path
from aria_index_static_v2 import build,get_page
from aria_materialized_authorial_composition import merge_entities,permitted
from aria_index_paged_catalog import sha
class Composite(unittest.TestCase):
    def test_mixed_sources(self):
        with tempfile.TemporaryDirectory() as td:
            p=Path(td);g="a"*64;u="11111111-1111-1111-1111-111111111111"
            def rows(n):return [dict(identity=dict(namespace="test",id=str(i)),title=str(i)) for i in range(n)]
            base=build(p/"base",g,[("entity/musicbrainz_artist/"+u+"/artist_recordings",rows(2))],{})
            artist="entity/musicbrainz_artist/"+u+"/aria_authorial_profile"
            related="entity/musicbrainz_artist/"+u+"/aria_related_station_seed"
            members="entity/aria_editorial_playlist/"+u+"/members"
            a=build(p/"a",g,[(artist,rows(1))],{});b=build(p/"b",g,[(members,rows(6))],{});c=build(p/"c",g,[(related,rows(8))],{})
            sources=[("prior",p/"a",a),("career",p/"b",b),("related",p/"c",c)]
            root,proof=merge_entities(base,"c"*64,iter(sources),p/"out","b"*64,3)
            self.assertEqual(root["directory"],base["directory"]);self.assertEqual(root["route_count"],4)
            overlay=dict(root,directory=root["authorial_directory"])
            for key,n in [(artist,1),(members,6),(related,8)]:self.assertEqual(get_page(p/"out",overlay,key)["rows"],rows(n))
            self.assertEqual(proof["probes"],3);self.assertFalse(permitted("related",members))
            with self.assertRaises(Exception):merge_entities(base,"c"*64,iter(sources+[sources[1]]),p/"duplicate","b"*64,4)
if __name__=="__main__":unittest.main()

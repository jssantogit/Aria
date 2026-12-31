import json,tempfile,unittest
from pathlib import Path
from aria_index_static_v2 import build,get_page
from aria_full_authorial_composition import compose_full,allowed,ROOT
from aria_index_paged_catalog import sha
class FullCompositionTest(unittest.TestCase):
    def test_full_overlay(self):
        with tempfile.TemporaryDirectory() as td:
            p=Path(td);g="a"*64
            uid="11111111-1111-1111-1111-111111111111"
            def rows(n):return [dict(identity=dict(namespace="test",id=str(i)),title=str(i)) for i in range(n)]
            base=build(p/"base",g,[("entity/musicbrainz_artist/"+uid+"/artist_recordings",rows(53))],{})
            profile="entity/musicbrainz_artist/"+uid+"/aria_authorial_profile"
            member="entity/aria_editorial_playlist/"+uid+"/members"
            a=build(p/"a",g,[(profile,rows(1))],{})
            b=build(p/"b",g,[(member,rows(57))],{})
            receipt=compose_full("entities",base,sha((p/"base"/ROOT).read_bytes()),[(p/"a",a),(p/"b",b)],p/"out","b"*64)
            root=json.loads((p/"out"/ROOT).read_bytes())
            self.assertEqual(root["directory"],base["directory"])
            self.assertEqual(root["route_count"],3)
            self.assertEqual(receipt["route_probes"],4)
            overlay=dict(root,directory=root["authorial_directory"])
            self.assertEqual(get_page(p/"out",overlay,profile)["rows"],rows(1))
            self.assertEqual(get_page(p/"out",overlay,member,dict(generation=g,route=member,page=1))["rows"],rows(57)[50:])
            self.assertFalse(allowed("entities","entity/musicbrainz_artist/"+uid+"/artist_recordings"))
            self.assertFalse(allowed("lookup",profile))
            with self.assertRaises(Exception):compose_full("entities",base,"a"*64,[(p/"a",a),(p/"a",a)],p/"dupe","b"*64)
if __name__=="__main__":unittest.main()

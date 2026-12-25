import unittest
from aria_index_vpop_classification import identity,classify,lookup,assemble
GID="12345678-1234-4234-8234-123456789abc"
M={"apple_id":"123","title":"Example","credit":"Singer","duration_ms":100000,"isrc":"USABC2400001"}
R={"id":GID,"video":False,"title":"Example","length":101000,"artist-credit":[{"name":"Singer"}],"isrcs":["USABC2400001"]}
G={"genres":[{"name":"v-pop","count":1}]}
class TestClassification(unittest.TestCase):
    def test_identity(self):
        self.assertEqual(identity(M,R),"exact_isrc_title_credit_duration")
        link={"target-type":"url","type":"streaming","url":{"resource":"https://music.apple.com/vn/song/example/123"}}
        self.assertEqual(identity(M,{**R,"isrcs":[],"relations":[link]}),"explicit_recording_apple_link_title_credit_duration")
        for changes in ({"isrcs":[]},{"length":104000},{"video":True},{"artist-credit":[{"name":"Other"}]},{"isrcs":["USABC2400002"],"relations":[link]},{"isrcs":[],"relations":[{**link,"ended":True}]}):
            self.assertIsNone(identity(M,{**R,**changes}))
    def test_genre_scope(self):
        self.assertEqual(classify(R,[G],False)["tier"],"release_group_context_only")
        self.assertFalse(classify(R,[G],False)["strict_joint"])
        self.assertTrue(classify({**R,**G},[G],False)["strict_joint"])
        self.assertEqual(classify(R,[],True)["tier"],"direct_wikidata_recording")
        self.assertFalse(classify(R,[],True)["strict_joint"])
        self.assertEqual(classify({**R,**G,"tags":[{"name":"v-pop","count":-1}]},[G],True)["tier"],"negative_veto")
    def test_no_title_only(self):
        class Fake:
            def get(self,path,retries=1):
                if path.startswith("isrc/"):return "http404",None,0
                if path.startswith("recording/?"):return "http200",{"count":1,"recordings":[{**R,"artist-credit":[{"name":"Singer","artist":{"id":GID}}]}]},0
                return "http200",{**R,"isrcs":[]},0
        self.assertIsNone(lookup(Fake(),M,set(),{GID},None)[0])
        self.assertIsNone(lookup(Fake(),M,{GID},set(),None)[0])
if __name__=="__main__":unittest.main()

import unittest
from aria_index_pop_regional_depth_prepare import items,names
from aria_index_pop_regional_depth_audit import same_recording

class PopDepthTest(unittest.TestCase):
    def test_typed_current_claims(self):
        item={"claims":{"P136":[{"rank":"normal","mainsnak":{"datavalue":{"value":{"id":"Q5398894"}}}},
                              {"rank":"deprecated","mainsnak":{"datavalue":{"value":{"id":"Q1"}}}}]},
              "labels":{"vi":{"value":"Tên"}},"aliases":{"en":[{"value":"Name"}]}}
        self.assertEqual(items(item,"P136"),{"Q5398894"})
        self.assertEqual(set(names(item)),{"Tên","Name"})
    def test_strict_identity_not_title_only(self):
        m={"title":"Example","credit":"Artist","isrc":"USABC2400001","duration_ms":100000}
        r={"title":"Example","artist-credit":[{"name":"Artist"}],"isrcs":["USABC2400001"],"video":False,"length":101000}
        self.assertTrue(same_recording(m,r))
        for ch in ({"video":True},{"length":104000},{"isrcs":["USABC2400002"]},{"artist-credit":[{"name":"Other"}]}):
            self.assertFalse(same_recording(m,{**r,**ch}))
if __name__=="__main__":unittest.main()

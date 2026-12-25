import unittest
from aria_index_specialist_census_ams import strong
from aria_index_specialist_census_enrich import lead

class SpecialistEvidenceTest(unittest.TestCase):
    def test_strict_match(self):
        seed={"title":"Example","credit":"Example Artist","isrcs":["USABC2400001"],"duration_ms":100000,"linked_song_ids":["1"]}
        hit={"id":"1","title":"Example","artist":"Example Artist","isrc":"USABC2400001","duration_ms":101000}
        self.assertTrue(strong(seed,hit))
        for change in ({"isrc":"USABC2400002"},{"duration_ms":None},{"duration_ms":104000},{"artist":"Other"},{"title":"Example Live"}):
            self.assertFalse(strong(seed,{**hit,**change}))
    def test_artist_lead(self):
        self.assertIsNone(lead({}))
        self.assertEqual(lead({"artist-credit":[{"artist":{"id":"lead"}},{"artist":{"id":"secondary"}}]}),"lead")
if __name__=="__main__": unittest.main()

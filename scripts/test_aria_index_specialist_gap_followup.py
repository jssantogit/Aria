import json
import unittest
from pathlib import Path
from aria_index_specialist_gap_followup import exact_path,trusted,reference_query,current_url,artist_fact,release_fact,GAPS

class Fake:
    def get(self,path,retries=1):
        return "http200",{"count":1,"releases":[{"id":"00000000-0000-4000-8000-000000000001",
               "title":"Example","artist-credit":[{"name":"Artist"}],"date":"1973",
               "label-info":[{"catalog-number":"CAT 123","label":{"name":"Label"}}],"barcode":"012345"}]},0

class GapFollowupTest(unittest.TestCase):
    def setUp(self):
        self.s={r["id"]:r for r in json.loads(Path("docs/research/aria-specialist-source-registry.json").read_text())["sources"]}
    def test_scope(self):
        self.assertEqual(len(GAPS),16)
        r=self.s["45worlds"]
        self.assertTrue(exact_path("https://www.45worlds.com/78rpm/record/123",r,"release"))
        self.assertFalse(exact_path("https://www.45worlds.com/78rpm/record/123",r,"artist"))
        self.assertIsNone(trusted("https://45worlds.com.evil.example/78rpm/record/123",r))
        self.assertFalse(exact_path("https://circlechart.kr/chart",self.s["circle_chart"],"recording"))
        self.assertFalse(exact_path("https://www.riddimguide.com/tunedb/riddim_Test/",self.s["riddimguide"],"recording"))
        self.assertIn("wdt:P5813",reference_query(r))
    def test_current_claim(self):
        u="https://example.org/abc"
        snak={"datavalue":{"value":u}}
        item={"claims":{"P973":[{"mainsnak":snak,"rank":"normal"}]}}
        self.assertTrue(current_url(item,u,"described_at_url"))
        self.assertFalse(current_url(item,u,"described_by_reference_url"))
    def test_release_conflict(self):
        f={"catalog":"CAT 123","artist":"Artist","title":"Example","year":1973,"label":"Label","barcode":"12345"}
        self.assertEqual(release_fact(Fake(),f)["status"],"corroborated_release_fact")
        self.assertEqual(release_fact(Fake(),{**f,"year":1974})["status"],"ambiguous_or_unconfirmed_fact")
        self.assertEqual(release_fact(Fake(),{**f,"barcode":"999"})["status"],"ambiguous_or_unconfirmed_fact")
if __name__=="__main__":unittest.main()

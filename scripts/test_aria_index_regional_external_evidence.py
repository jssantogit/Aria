import unittest,json
from aria_index_regional_external_evidence import seeds,fact_tier,album_matches
class EvidenceTests(unittest.TestCase):
    def setUp(self):
        self.fact={"id":"a","genre":"v-pop","apple_id":"123","title":"X","credits":["Y"],"album_id":"456","scope":"specialist_single_release_genre","refs":["https://example.org"],"apple_identity_url":"https://music.apple.com/us/song/123"}
    def test_release_context_not_recording(self):
        self.assertEqual(fact_tier(self.fact,[{"album_ids":["456"]}]),"release_scope_review")
        self.assertEqual(fact_tier(self.fact,[{"album_ids":["999"]}]),"edition_unconfirmed_or_conflict")
    def test_native_review_not_strict(self):
        f={**self.fact,"scope":"press_direct_song_genre"}
        self.assertEqual(fact_tier(f,[{"album_id":"456"}]),"press_track_native_id_review")
        self.assertEqual(fact_tier(f,[{"album_id":"456"}],{"id":"x"},{"negative_veto":True}),"mb_negative_veto")
    def test_seed_namespace(self):
        self.assertEqual(seeds({"facts":[self.fact]})["seeds"][0]["qid"],"fact:a")
        with self.assertRaises(ValueError):seeds({"facts":[self.fact,self.fact]})
if __name__=="__main__":unittest.main()

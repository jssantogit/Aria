import unittest
from unittest.mock import patch
from pathlib import Path
from aria_source_app_projection import strong,project
A="12345678-1234-4234-8234-123456789abc"
B="12345678-1234-4234-8234-123456789abd"
S={"mbid":A,"title":"Song","credit":"Artist","duration_ms":180000,"lead_mbid":B,"isrcs":["USAAA1234567"],"linked_song_ids":["123"],"routes":[{"route":"rock","votes":4,"sources":["test"]}]}
O={"mbid":A,"apple_id":"123","storefront":"br","title":"Song","credit":"Artist","duration_ms":180000,"isrc":"USAAA1234567","proof":"direct_link_and_metadata"}
H={"scope":"typed_offline_provider_identity_hints_not_availability","snapshot":"20261216-002810","source_index_sha256":"a"*64,"queue_sha256":"b"*64,"recordings":[S],"artists":[{"mbid":B,"name":"Artist","apple_id":"456","routes":["rock"]}]}
V={"scope":"br_metadata_identity_only_no_playback","snapshot":H["snapshot"],"source_index_sha256":H["source_index_sha256"],"queue_sha256":H["queue_sha256"],"recordings":[O],"artists":[{"mbid":B,"name":"Artist","apple_id":"456","storefront":"br","artwork_declared":True}]}
OLD={"schema":1,"purpose":"bounded_editorial_hints_not_genre_admission","artists":[{"route":"v-pop","storefront":"br","id":"555","name":"Old","qid":"Q123","tier":"artist_context_review"}]}
class ProjectionTest(unittest.TestCase):
    def test_strong_identity(self):
        self.assertTrue(strong(S,O))
        self.assertFalse(strong(S,{**O,"isrc":"USAAA1234568"}))
        self.assertFalse(strong(S,{**O,"apple_id":"999","isrc":""}))
        self.assertFalse(strong(S,{**O,"credit":"Other"}))
    def test_scope_and_prior_seed_preserved(self):
        with patch("aria_source_app_projection.read_categories",return_value=[{"route":"rock"}]),patch("aria_source_app_projection.read_label_crosswalk",return_value={}):
            a,t,s=project(H,V,OLD,Path("."),{})
            self.assertEqual(a["artists"][0],OLD["artists"][0])
            self.assertEqual(s["projected_tracks_distinct"],1)
            self.assertEqual(t["recordings"][0]["route"],"rock")
            self.assertEqual(a["artists"][1]["mbid"],B)
            with self.assertRaises(ValueError):project(H,{**V,"recordings":[{**O,"credit":"Wrong"}]},OLD,Path("."),{})
if __name__=="__main__":unittest.main()

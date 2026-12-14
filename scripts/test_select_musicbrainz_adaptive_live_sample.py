import unittest
from select_musicbrainz_adaptive_live_sample import select


class AdaptiveLiveSampleTest(unittest.TestCase):
    def fixture(self):
        pairs = [("hip-hop", "hip hop"), ("rnb", "r&b"), ("indie pop", "indie pop"),
                 ("unmatched", None), ("skipped", "skipped")]
        inv = {"categories": []}
        div = {"categories": []}
        props = {"entries": "3"}
        for i, (route, tag) in enumerate(pairs):
            inv["categories"].append({"route": route, "mbid": str(i) if tag else None,
                                      "mb_query_candidate": tag})
            chosen = i < 3
            div["categories"].append({"route": route, "matched": tag is not None,
                "recommended_target": 24 if chosen else None,
                "recommended_candidate_rows": 24 if chosen else 0,
                "recommended_artist_floor_reached": chosen,
                "recommended_distinct_artists": 10 if chosen else 0,
                "recommended_release_group_diversity": ({
                    "recordings":24,"release_group_memberships":30,
                    "distinct_release_groups":8,"distinct_album_groups":6,
                    "largest_album_group_share":1/12,"largest_release_group_share":1/12,
                } if chosen and i==0 else ({
                    "recordings":24,"release_group_memberships":40,
                    "distinct_release_groups":12,"distinct_album_groups":8,
                    "largest_album_group_share":1/12,"largest_release_group_share":1/12,
                } if chosen and i==1 else ({
                    "recordings":24,"release_group_memberships":32,
                    "distinct_release_groups":10,"distinct_album_groups":5,
                    "largest_album_group_share":1/12,"largest_release_group_share":1/12,
                } if chosen else None))})
            if chosen:
                props.update({f"entry.{i}.tag": tag, f"entry.{i}.target": "24",
                              f"entry.{i}.rows": "24"})
        return props, inv, div

    def test_aliases_use_official_tags_and_unmatched_are_not_indexed(self):
        props, inv, div = self.fixture()
        live, diverse = select(props, inv, div, 3, 2)
        self.assertEqual({"hip hop", "r&b", "indie pop"}, set(live))
        self.assertEqual(["r&b", "hip hop"], diverse)
        self.assertTrue(set(diverse) <= set(live))

    def test_lower_album_concentration_breaks_a_diversity_count_tie(self):
        props, inv, div = self.fixture()
        div["categories"][1]["recommended_release_group_diversity"].update({
            "distinct_release_groups":8,"distinct_album_groups":6,
            "largest_album_group_share":0.05,"largest_release_group_share":0.1,
        })
        div["categories"][0]["recommended_release_group_diversity"].update({
            "largest_album_group_share":0.5,"largest_release_group_share":0.75,
        })
        live, diverse = select(props, inv, div, 3, 1)
        self.assertEqual(["r&b"], diverse)
        self.assertEqual(3,len(live))

    def test_missing_release_group_evidence_fails_closed(self):
        props, inv, div = self.fixture()
        div["categories"][0].pop("recommended_release_group_diversity")
        with self.assertRaisesRegex(ValueError,"release-group"):
            select(props, inv, div, 3, 2)

    def test_descriptor_mismatch_fails_closed(self):
        props, inv, div = self.fixture()
        props["entry.0.tag"] = "hip-hop"
        with self.assertRaises(ValueError):
            select(props, inv, div, 3, 2)

    def test_missing_recommendation_fails_closed(self):
        props, inv, div = self.fixture()
        props["entries"] = "2"
        with self.assertRaises(ValueError):
            select(props, inv, div, 2, 1)

    def test_insufficient_diversity_fails_closed(self):
        props, inv, div = self.fixture()
        div["categories"][0]["recommended_artist_floor_reached"] = False
        div["categories"][1]["recommended_artist_floor_reached"] = False
        with self.assertRaises(ValueError):
            select(props, inv, div, 3, 2)


if __name__ == "__main__":
    unittest.main()

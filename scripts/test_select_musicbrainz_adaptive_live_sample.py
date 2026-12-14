import unittest
import json
import tempfile
import subprocess
import sys
from pathlib import Path
from select_musicbrainz_adaptive_live_sample import select


class AdaptiveLiveSampleTest(unittest.TestCase):
    def fixture(self):
        pairs = [("hip-hop", "hip hop"), ("rnb", "r&b"), ("indie pop", "indie pop"),
                 ("unmatched", None), ("skipped", "skipped")]
        inventory = {"categories": []}
        diversity = {"categories": []}
        properties = {"entries": "3"}
        metrics = [
            {"recordings": 24, "release_group_memberships": 32,
             "distinct_release_groups": 8, "distinct_album_groups": 6,
             "largest_album_group_share": 1/12, "largest_release_group_share": 1/12},
            {"recordings": 24, "release_group_memberships": 40,
             "distinct_release_groups": 12, "distinct_album_groups": 8,
             "largest_album_group_share": 1/12, "largest_release_group_share": 1/12},
            {"recordings": 24, "release_group_memberships": 34,
             "distinct_release_groups": 10, "distinct_album_groups": 5,
             "largest_album_group_share": 1/12, "largest_release_group_share": 1/12},
        ]
        for i, (route, tag) in enumerate(pairs):
            chosen = i < 3
            inventory["categories"].append({
                "route": route,
                "mbid": str(i) if tag is not None else None,
                "mb_query_candidate": tag,
            })
            group_metrics = dict(metrics[i]) if chosen else None
            diversity["categories"].append({
                "route": route,
                "matched": tag is not None,
                "recommended_target": 24 if chosen else None,
                "recommended_candidate_rows": 24 if chosen else 0,
                "recommended_artist_floor_reached": chosen,
                "recommended_distinct_artists": 10 if chosen else 0,
                "recommended_release_group_diversity": group_metrics,
            })
            if chosen:
                properties.update({
                    f"entry.{i}.tag": tag,
                    f"entry.{i}.target": "24",
                    f"entry.{i}.rows": "24",
                })
        return properties, inventory, diversity

    def test_aliases_use_official_tags_and_unmatched_are_not_indexed(self):
        properties, inventory, diversity = self.fixture()
        live, diverse = select(properties, inventory, diversity, 3, 2)
        self.assertEqual({"hip hop", "r&b", "indie pop"}, set(live))
        self.assertEqual(["r&b", "hip hop"], diverse)
        self.assertTrue(set(diverse) <= set(live))

    def test_cli_exports_selected_tags_and_aggregate(self):
        properties, inventory, diversity = self.fixture()
        inventory["snapshot"] = diversity["snapshot"] = "20261210-162346"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/"expected.properties").write_text("".join(f"{k}={v}\n" for k,v in properties.items()))
            (root/"inventory.json").write_text(json.dumps(inventory))
            (root/"diversity.json").write_text(json.dumps(diversity))
            result = subprocess.run([sys.executable, str(Path(__file__).with_name("select_musicbrainz_adaptive_live_sample.py")),
                "--properties", str(root/"expected.properties"), "--inventory", str(root/"inventory.json"),
                "--diversity", str(root/"diversity.json"), "--env", str(root/"env"),
                "--live-count", "3", "--diversity-count", "2"], check=True, capture_output=True, text=True)
            report = json.loads(result.stdout.removeprefix("MB_ADAPTIVE_LIVE_SAMPLE "))
            self.assertEqual(["r&b", "hip hop"], [x["tag"] for x in report["diversity_genres"]])
            self.assertIn("ARIA_MB_SHARD_DIVERSITY_TAGS=r&b|hip hop", (root/"env").read_text())

    def test_recovered_route_prioritized_after_diversity_controls(self):
        properties, inventory, diversity = self.fixture()
        diversity["categories"][0]["recommended_cap"] = 2304
        live, diverse = select(properties, inventory, diversity, 2, 1)
        self.assertEqual(["r&b"], diverse)
        self.assertEqual(["r&b", "hip hop"], live)

    def test_descriptor_mismatch_fails_closed(self):
        properties, inventory, diversity = self.fixture()
        properties["entry.0.tag"] = "hip-hop"
        with self.assertRaises(ValueError):
            select(properties, inventory, diversity, 3, 2)

    def test_missing_recommendation_fails_closed(self):
        properties, inventory, diversity = self.fixture()
        properties["entries"] = "2"
        with self.assertRaises(ValueError):
            select(properties, inventory, diversity, 2, 1)

    def test_insufficient_diversity_fails_closed(self):
        properties, inventory, diversity = self.fixture()
        diversity["categories"][0]["recommended_artist_floor_reached"] = False
        diversity["categories"][1]["recommended_artist_floor_reached"] = False
        with self.assertRaises(ValueError):
            select(properties, inventory, diversity, 3, 2)

    def test_lower_album_concentration_breaks_a_diversity_count_tie(self):
        properties, inventory, diversity = self.fixture()
        diversity["categories"][1]["recommended_release_group_diversity"].update({
            "distinct_release_groups": 8, "distinct_album_groups": 6,
            "largest_album_group_share": 0.05, "largest_release_group_share": 0.1,
        })
        diversity["categories"][0]["recommended_release_group_diversity"].update({
            "largest_album_group_share": 0.5, "largest_release_group_share": 0.75,
        })
        live, diverse = select(properties, inventory, diversity, 3, 1)
        self.assertEqual(["r&b"], diverse)
        self.assertEqual(3, len(live))

    def test_missing_release_group_evidence_fails_closed(self):
        properties, inventory, diversity = self.fixture()
        diversity["categories"][0].pop("recommended_release_group_diversity")
        with self.assertRaises(ValueError):
            select(properties, inventory, diversity, 3, 2)


if __name__ == "__main__":
    unittest.main()

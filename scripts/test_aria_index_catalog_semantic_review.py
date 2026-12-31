import unittest

from aria_index_catalog_semantic_review import adjudicate, compatible, precision, review_sample


class SemanticReviewTest(unittest.TestCase):
    def test_aliases_do_not_promote_parent_metal_to_djent(self):
        self.assertTrue(compatible("djent", "Djent"))
        self.assertFalse(compatible("djent", "Metal"))
        self.assertTrue(compatible("v-pop", "V-Pop"))
        self.assertTrue(compatible("rnb", "R&B"))

    def test_independent_release_group_yes(self):
        recording = {"genres": [], "tags": [{"name": "djent", "count": 2}], "releases": []}
        result = adjudicate("djent", "A", recording, {"release_group_labels": ["djent"]})
        self.assertEqual(result["verdict"], "YES")
        self.assertIn("mb_release_group", result["independent_source"])

    def test_tier_a_selection_tag_alone_is_unknown(self):
        recording = {"genres": [], "tags": [{"name": "thrash metal", "count": 3}], "releases": []}
        result = adjudicate("thrash metal", "A", recording, {})
        self.assertEqual(result["verdict"], "UNKNOWN")
        self.assertTrue(result["selection_tag"])

    def test_priority_conflict_is_no(self):
        recording = {"genres": [{"name": "pop"}], "tags": [], "releases": []}
        result = adjudicate("djent", "C", recording, {"wikidata_labels": ["pop music"]})
        self.assertEqual(result["verdict"], "NO")

    def test_missing_recording_is_unknown(self):
        result = adjudicate("v-pop", "B", None, {})
        self.assertEqual(result["verdict"], "UNKNOWN")

    def test_precision_ignores_unknown(self):
        rows = [
            {"verdict": "YES"},
            {"verdict": "NO"},
            {"verdict": "UNKNOWN"},
        ]
        stats = precision(rows)
        self.assertEqual(stats["precision"], 50.0)
        self.assertEqual(stats["unknown"], 1)

    def test_offline_fixture_review(self):
        sample = [{
            "sample_id": "abc",
            "route": "v-pop",
            "tier": "B",
            "mbid": "00000000-0000-0000-0000-000000000001",
            "fixture": {"genres": [{"name": "v-pop"}], "tags": [], "releases": []},
            "extras": {},
        }]
        report = review_sample(sample, live=False)
        self.assertEqual(report["samples"][0]["verdict"], "YES")
        self.assertEqual(report["priority"]["v-pop"]["yes"], 1)


if __name__ == "__main__":
    unittest.main()

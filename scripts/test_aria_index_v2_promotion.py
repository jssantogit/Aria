import json
import tempfile
import unittest
from pathlib import Path

from aria_index_v2_promotion import is_promoted, load_promotion, promoted_entries, slice_status

ROOT = Path(__file__).resolve().parents[1]
RECORD = ROOT / "docs" / "aria-index-v2-promotion.json"
ASSET = ROOT / "app" / "src" / "main" / "assets" / "aria-index-v2-promotion.json"


class PromotionPolicyTest(unittest.TestCase):
    def test_only_eleven_vpop_a_entries_are_promoted(self):
        record = load_promotion(RECORD)
        entries = promoted_entries(record)
        self.assertEqual(len(entries), 11)
        self.assertEqual({(row["route"], row["tier"]) for row in entries}, {("v-pop", "A")})
        self.assertTrue(all(row["identity_status"] in {"AMS_ISRC_MATCH", "AMS_EXPLICIT_LINK_MATCH"} for row in entries))
        self.assertTrue(all(row["semantic_verdict"] == "YES" for row in entries))
        self.assertEqual(slice_status("v-pop", "A", record), "promoted")
        for route, tier in (
            ("djent", "A"),
            ("thrash metal", "A"),
            ("v-pop", "B"),
            ("v-pop", "C"),
            ("djent", "B"),
            ("thrash metal", "C"),
            ("folk", "A"),
        ):
            self.assertEqual(slice_status(route, tier, record), "pending")
            self.assertFalse(is_promoted(route, tier, entries[0]["mbid"], record))

    def test_metadata_only_cannot_be_promoted(self):
        record = load_promotion(RECORD)
        forged = json.loads(RECORD.read_text(encoding="utf-8"))
        forged["promoted"][0]["identity_status"] = "AMS_METADATA_ONLY"
        forged["promoted"][0]["proof"] = "metadata"
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "promotion.json"
            path.write_text(json.dumps(forged), encoding="utf-8")
            with self.assertRaises(ValueError):
                load_promotion(path)
        self.assertFalse(is_promoted("v-pop", "B", record["promoted"][0]["mbid"], record))

    def test_disabled_record_promotes_nothing(self):
        record = load_promotion(RECORD)
        record["enabled"] = False
        self.assertEqual(promoted_entries(record), [])
        self.assertEqual(slice_status("v-pop", "A", record), "pending")
        self.assertFalse(is_promoted("v-pop", "A", record["promoted"][0]["mbid"], record))

    def test_runtime_asset_matches_the_promotion_record(self):
        self.assertEqual(RECORD.read_text(encoding="utf-8"), ASSET.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()

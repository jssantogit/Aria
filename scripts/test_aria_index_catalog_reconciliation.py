import unittest

from aria_index_catalog_reconciliation import reconcile


class ReconciliationTest(unittest.TestCase):
    def test_retry_and_normalized_match_improve_baseline_miss(self):
        live = {
            "snapshot": "20261216-002810",
            "samples": [
                {
                    "sample_id": "aaa",
                    "route": "v-pop",
                    "tier": "A",
                    "baseline_status": "MB_INCONCLUSIVE",
                    "mb_http": "http200",
                    "title": "Anh chưa từng biết",
                    "credit": "Mỹ Tâm",
                    "isrcs": ["VNA0A1234567"],
                    "duration_ms": 240000,
                    "release_titles": ["Tâm 9"],
                    "linked_song_ids": [],
                    "search_complete": True,
                    "candidates": [{
                        "id": "111",
                        "title": "Anh chua tung biet",
                        "artist": "My Tam",
                        "isrc": "VNA0A1234567",
                        "duration_ms": 240200,
                        "album": "Tam 9",
                        "genre_names": ["Pop"],
                    }],
                    "linked_rows": [],
                },
                {
                    "sample_id": "bbb",
                    "route": "djent",
                    "tier": "B",
                    "baseline_status": "AMS_NO_PROOF",
                    "mb_http": "http200",
                    "title": "Until the Very End",
                    "credit": "Nervosa feat. Guilherme Miranda",
                    "isrcs": [],
                    "duration_ms": 200000,
                    "release_titles": ["Downfall of Mankind"],
                    "linked_song_ids": [],
                    "search_complete": True,
                    "candidates": [{
                        "id": "222",
                        "title": "Until the Very End",
                        "artist": "Nervosa",
                        "isrc": None,
                        "duration_ms": 200400,
                        "album": "Downfall of Mankind",
                        "genre_names": ["Metal"],
                    }],
                    "linked_rows": [],
                },
            ],
        }
        report = reconcile(live)
        self.assertEqual(report["improved"]["tiers"]["ALL"]["strong"], 1)
        self.assertEqual(report["improved"]["tiers"]["ALL"]["metadata_only"], 1)
        self.assertEqual(report["improved"]["tiers"]["ALL"]["inconclusive"], 0)
        statuses = {row["sample_id"]: row["identity_status"] for row in report["samples"]}
        self.assertEqual(statuses["aaa"], "AMS_ISRC_MATCH")
        self.assertEqual(statuses["bbb"], "AMS_METADATA_ONLY")


if __name__ == "__main__":
    unittest.main()

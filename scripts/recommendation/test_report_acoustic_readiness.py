import unittest
from plan_acoustic_corpus import plan
from report_acoustic_readiness import summarize
from test_plan_acoustic_corpus import row


class ReadinessTest(unittest.TestCase):
    def fixture(self):
        result = plan([row(1, 1), row(2, 2, "valid"), row(3, 3, "test")])
        result["metadata_sha256"] = "a" * 64
        return result

    def test_review_excludes_holdout_and_never_approves(self):
        result = summarize(self.fixture())
        self.assertEqual(result["status"], "INSUFFICIENT_CANDIDATES")
        self.assertEqual(result["phases"]["HOLDOUT"], {"candidates": 1, "sealed": True})
        self.assertEqual(len(result["review_tasks"]), 2)
        self.assertFalse(result["audio_authorized"])
        self.assertTrue(all(t["review_decision"] == "PENDING" for t in result["review_tasks"]))
        self.assertTrue(all(t["candidate"]["split"] != "HOLDOUT" for t in result["review_tasks"]))
        self.assertEqual(len(result["review_tasks"][0]["candidate_digest"]), 64)

    def test_plan_tampering_and_cross_phase_groups_rejected(self):
        for field, value in [("counts", {}), ("status", "APPROVED"), ("metadata_sha256", "bad")]:
            data = self.fixture()
            data[field] = value
            with self.assertRaises(ValueError):
                summarize(data)
        data = self.fixture()
        data["candidates"][0]["rights_review"] = "APPROVED"
        with self.assertRaises(ValueError):
            summarize(data)
        data = self.fixture()
        data["candidates"][1]["artist_group"] = data["candidates"][0]["artist_group"]
        with self.assertRaises(ValueError):
            summarize(data)


if __name__ == "__main__":
    unittest.main()

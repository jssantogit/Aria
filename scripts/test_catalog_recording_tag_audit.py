import unittest
from catalog_recording_tag_audit import exact_vote, summarize, observe

class RecordingTagAuditTest(unittest.TestCase):
    def row(self, n=1, votes=2, tag="jazz fusion"):
        return {"id": f"00000000-0000-4000-8000-{n:012d}", "title": "Recording",
                "artist-credit": [{"artist": {"id": "00000000-0000-4000-8000-000000000099"}}],
                "tags": [{"name": tag, "count": votes}], "video": False,
                "releases": [{"id": "00000000-0000-4000-8000-000000000098", "status": "Official",
                              "release-group": {"primary-type": "Album"}}]}
    def test_exact_tag_and_vote_type(self):
        self.assertEqual(exact_vote(self.row(), "jazz fusion"), 2)
        self.assertIsNone(exact_vote(self.row(tag="jazz fusion rock"), "jazz fusion"))
        self.assertIsNone(exact_vote(self.row(votes=True), "jazz fusion"))
        row = self.row()
        row["tags"] *= 2
        self.assertIsNone(exact_vote(row, "jazz fusion"))
    def test_only_unique_positive_official_audio(self):
        row = self.row()
        rows = [row, row, self.row(2, 0), self.row(3, 1), self.row(4, 3),
                self.row(5, 4, "jazz"), dict(self.row(6), video=True),
                dict(self.row(7), releases=[])]
        r = summarize(rows, "jazz fusion")
        self.assertEqual(r["duplicate_mbid_rows"], 2)
        self.assertEqual(r["positive_exact_tag"], 3)
        self.assertEqual(r["official_audio_with_positive_tag"], 2)
        self.assertEqual(r["official_audio_two_votes"], 1)
        self.assertFalse(r["target_12_met"])
    def test_lookup_is_separate_and_pagination_uses_consumed_rows(self):
        owner = self
        calls = []
        class Client:
            def get(self, kind, ident, **params):
                calls.append((ident, params))
                if ident:
                    return owner.row(1)
                offset = int(params["offset"])
                return {"offset": offset, "count": 2,
                        "recordings": [owner.row(offset+1)]}
        r = observe(Client(), "jazz fusion")
        self.assertEqual(r["official_pages"], 2)
        self.assertEqual(r["official_sample"]["positive_exact_tag"], 2)
        self.assertEqual(calls[1][1]["offset"], "1")
        self.assertTrue(r["lookup"]["same_vote_count"])
    def test_late_transport_failure_preserves_official_observation(self):
        owner = self
        class Client:
            def get(self, kind, ident, **params):
                if ident:
                    raise OSError("lookup unavailable")
                if params["offset"] == "0" and "status:official" in params["query"]:
                    return {"offset": 0, "count": 2, "recordings": [owner.row()]}
                raise OSError("search unavailable")
        r = observe(Client(), "jazz fusion")
        self.assertEqual(r["status"], "partial")
        self.assertEqual(r["official_pages"], 1)
        self.assertEqual(r["official_sample"]["positive_exact_tag"], 1)
        self.assertEqual([e["stage"] for e in r["errors"]],
                         ["official_page_2", "lookup", "unrestricted_page"])

    def test_lookup_disagreement_is_not_complete(self):
        owner = self
        class Client:
            def get(self, kind, ident, **params):
                if ident:
                    return owner.row(votes=0)
                return {"offset": 0, "count": 1, "recordings": [owner.row()]}
        r = observe(Client(), "jazz fusion")
        self.assertEqual(r["status"], "partial")
        self.assertEqual(r["errors"][0]["error_type"], "EvidenceMismatch")

if __name__ == "__main__":
    unittest.main()

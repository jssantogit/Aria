import unittest
from plan_acoustic_corpus import plan


def row(n=1, artist=1, split="train", license_url="https://creativecommons.org/licenses/by/4.0/"):
    return dict(track_id=str(n), artist_id=str(artist), artist_name="Artist", track_title="Title",
                track_url="https://example.org/track/" + str(n), path=f"audio/{split}/rock/{n:06d}.mp3",
                split=split, genre="rock", license_url=license_url, commercial_ok="True",
                derivatives_ok="True", sha1=f"{n:040x}")


class CorpusPlanTest(unittest.TestCase):
    def test_conservative_candidates_are_not_clearance(self):
        rows = [row(), row(2, 2, "valid", "https://creativecommons.org/publicdomain/zero/1.0/"),
                row(3, 3, "test", "https://creativecommons.org/licenses/by-nc/4.0/"),
                row(4, 4, license_url="https://creativecommons.org/licenses/by-nd/4.0/"),
                row(5, 5, license_url="https://creativecommons.org/licenses/by-sa/4.0/"),
                row(6, 6, license_url="https://creativecommons.org.evil.test/licenses/by/4.0/")]
        result = plan(rows)
        self.assertEqual(result["counts"], {"CALIBRATION": 1, "VALIDATION": 1})
        self.assertEqual(result["excluded"], {"outside_conservative_license_subset": 4})
        self.assertTrue(all(c["rights_review"] == "REQUIRED" for c in result["candidates"]))
        self.assertEqual(result, plan(reversed(rows)))

    def test_malformed_and_leaking_metadata_fails(self):
        a = row()
        for b in [row(2, 1, "valid"), dict(row(2, 2), sha1=a["sha1"]),
                  dict(row(2, 2), track_id=a["track_id"]), dict(row(2, 2), path="../escape.mp3")]:
            with self.assertRaises(ValueError):
                plan([a, b])
        with self.assertRaises(ValueError):
            plan([{}])

    def test_flags_and_attribution_are_required(self):
        result = plan([dict(row(), commercial_ok="False"), dict(row(2, 2), artist_name=""),
                       dict(row(3, 3), track_url="")])
        self.assertFalse(result["candidates"])
        self.assertEqual(result["excluded"], {"license_flags_not_confirmed": 1,
                         "missing_attribution": 1, "missing_source_reference": 1})


if __name__ == "__main__":
    unittest.main()

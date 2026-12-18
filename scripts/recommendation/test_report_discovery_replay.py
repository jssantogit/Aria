import unittest
from report_discovery_replay import aggregate, PROFILES, MODES, WORLDS


def fixture():
    rows = []
    for world, ordinals in WORLDS.items():
        for ordinal in ordinals:
            for profile in PROFILES:
                for mode in MODES:
                    # One occupied profile per ordinal; all other cells undefined.
                    values = ("2,2,5.0,1.0,0.5,0.7,0.5,1.0,0.25,0.75,0.3,0.8,1,1,0,0,1,1,0"
                              if profile == "FOCUSED" else "0,0,,,,,,,,,,,0,0,0,0,0,0,0")
                    rows.append(f"ARIA_DISCOVERY_REPLAY_V1,{world},{ordinal},{profile},{mode},{values}")
    for profile in PROFILES:
        for mode in MODES:
            values = ("2,2,2,0.0,0.0,0.0,0.0,0.0,0.0,0,0,0,2,0,2,0"
                      if profile == "FOCUSED" else "0,0,0,,,,,,,0,0,0,0,0,0,0")
            rows.append(f"ARIA_MANUAL_STRATA_V1,350,{profile},{mode},FAMILIARITY,NO_PRIOR_OBSERVATION,{values}")
    return rows


class DiscoveryReportTest(unittest.TestCase):
    def test_worlds_and_original_diagnostic_are_separate(self):
        result = aggregate(fixture())
        self.assertEqual(result["rows"], 75)
        self.assertEqual(result["original_diagnostic"]["choices"], 6)
        self.assertEqual(result["new_calibration"]["choices"], 24)
        self.assertEqual(result["worlds"]["12345"]["choices"], 12)
        self.assertEqual(result["new_calibration"]["pools_at_most_10"], 24)
        self.assertEqual(result["new_calibration"]["pooled"]["uniform_hit"], 1.0)
        self.assertEqual(result["new_calibration"]["pooled"]["reference_mrr"], 0.25)
        self.assertEqual(result["new_calibration"]["transitions"], [12, 12, 0, 0, 12, 12, 0])

    def test_missing_duplicate_and_inconsistent_support_rejected(self):
        rows = fixture()
        for invalid in (rows[1:], rows + [rows[0]], rows[:-15] + [rows[-15].replace(
                ",2,2,2,0.0,0.0,0.0,0.0,0.0,0.0,0,0,0,2,0,2,0",
                ",0,0,0,,,,,,,0,0,0,0,0,0,0")] + rows[-14:]):
            with self.assertRaises(ValueError):
                aggregate(invalid)

    def test_nonfinite_and_invalid_controls_rejected(self):
        rows = fixture()
        for replacement in ("NaN", "0.4"):
            with self.assertRaises(ValueError):
                aggregate([rows[0].replace(",5.0,1.0,", f",5.0,{replacement},")] + rows[1:])
        with self.assertRaises(ValueError):
            aggregate([rows[0].replace(",0.25,0.75,", ",0.9,0.75,")] + rows[1:])


if __name__ == "__main__":
    unittest.main()

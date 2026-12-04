import unittest
from report_discovery_factor import aggregate, PROFILES, MODES, WORLDS


def fixture():
    rows = []
    for world, ordinals in WORLDS.items():
        for ordinal in ordinals:
            for profile in PROFILES:
                for mode in MODES:
                    if profile == "FOCUSED":
                        values = "4,2,1,1,7.0,5.0,2,1.0,0.45,0.6,0.5,1.0,0.25,0.75,0.3,0.8,1,1,0,0,1,1,0"
                    elif profile == "PASSIVE":
                        values = ",".join(["1", "0", "1", "0", "6.0", "", "0"] + [""] * 9 + ["0"] * 7)
                    else:
                        values = ",".join(["0", "0", "0", "0", "", "", "0"] + [""] * 9 + ["0"] * 7)
                    rows.append(f"ARIA_DISCOVERY_FACTOR_V1,{world},{ordinal},{profile},{mode},{values}")
    return rows


class DiscoveryFactorReportTest(unittest.TestCase):
    def test_matched_and_all_target_denominators(self):
        result = aggregate(fixture())
        self.assertEqual(result["rows"], 60)
        row = result["overall"]
        self.assertEqual(row["unseen_targets"], 60)
        self.assertEqual(row["matched_targets"], 24)
        self.assertEqual(row["empty_supported_pool"], 24)
        self.assertEqual(row["unsupported_target"], 12)
        self.assertEqual(row["support_coverage"], 0.4)
        self.assertEqual(row["conditional"]["reference_hit"], 0.5)
        self.assertEqual(row["all_targets"]["reference_hit"], 0.2)
        self.assertEqual(row["conditional"]["challenger_hit"], 1.0)
        self.assertEqual(row["all_targets"]["challenger_hit"], 0.4)
        self.assertEqual(row["matched_transitions"], [12, 12, 0, 0, 12, 12, 0])
        passive = result["profiles"]["PASSIVE"]
        self.assertIsNone(passive["conditional"]["reference_hit"])
        self.assertEqual(passive["all_targets"]["reference_hit"], 0.0)
        self.assertIsNone(result["profiles"]["DRIFT"]["all_targets"]["reference_hit"])

    def test_reject_missing_duplicate_and_misaligned_rating_modes(self):
        rows = fixture()
        for broken in (rows[:-1], rows + [rows[0]],
                       [rows[0].replace(",4,2,1,1,7.0,", ",5,2,2,1,7.0,")] + rows[1:]):
            with self.assertRaises(ValueError):
                aggregate(broken)

    def test_reject_inconsistent_counts_and_nonfinite(self):
        rows = fixture()
        for broken in (rows[0].replace(",4,2,1,1,", ",4,2,0,1,"),
                       rows[0].replace(",7.0,5.0,", ",7.0,NaN,"),
                       rows[0].replace(",2,1.0,0.45,", ",2,0.5,0.45,"),
                       rows[0].replace(",0.5,1.0,0.25,", ",0.9,1.0,0.25,")):
            with self.assertRaises(ValueError):
                aggregate([broken] + rows[1:])


if __name__ == "__main__":
    unittest.main()

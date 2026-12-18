import unittest
from report_manual_replay import aggregate, PROFILES, MODES, GROUPS


def fixture():
    rows = []
    for profile in PROFILES:
        for mode in MODES:
            for axis, groups in GROUPS.items():
                for i, group in enumerate(groups):
                    values = ("2,2,2,0.5,1.0,0.5,0.75,0.5,0.8154648768,1,1,0,0,1,1,0"
                              if i == 0 else "0,0,0,,,,,,,0,0,0,0,0,0,0")
                    rows.append(f"ARIA_MANUAL_STRATA_V1,350,{profile},{mode},{axis},{group},{values}")
    return rows


class ReplayReportTest(unittest.TestCase):
    def test_complete_matrix_and_no_double_count(self):
        rows = fixture()
        result = aggregate(rows)
        self.assertEqual(result["rows"], 105)
        overall = result["overall"]
        self.assertEqual(overall["choices"], 30)
        self.assertEqual(overall["transitions"], [15, 15, 0, 0, 15, 15, 0])
        self.assertEqual(overall["pooled_hit"], [0.5, 1.0])
        self.assertEqual(overall["defined_cells"], 15)
        self.assertEqual(overall["macro_hit_delta"], 0.5)
        self.assertIsNone(result["by_group"]["RATING"]["NEUTRAL"]["pooled_hit"][0])

    def test_duplicate_missing_and_marginal_mismatch(self):
        rows = fixture()
        for broken in (rows[:-1], rows + [rows[0]], rows[:3] + [rows[3].replace("0.75", "0.65")] + rows[4:]):
            with self.assertRaises(ValueError):
                aggregate(broken)

    def test_nonfinite_and_invalid_transition_rejected(self):
        rows = fixture()
        for replacement in ("NaN", "1.5"):
            with self.assertRaises(ValueError):
                aggregate([rows[0].replace("0.75", replacement)] + rows[1:])
        with self.assertRaises(ValueError):
            aggregate([rows[0].replace(",1,1,0,0,1,1,0", ",2,1,0,0,1,1,0")] + rows[1:])


if __name__ == "__main__":
    unittest.main()

import unittest
from report_personal_sessions import aggregate, CONDITIONS, WORLDS, PROFILES, MODES, summarize


def fixture():
    rows = []
    for condition in CONDITIONS:
        for profile in PROFILES:
            for mode in MODES:
                a = "2,1,1,,1,1,0"
                b = "4,1,3,5,2,2,1" if condition == "clean" else a
                rows.append(f"ARIA_PERSONAL_SESSION_V1,390,{profile},{mode},{condition},8,{a},{b}")
    for world, ordinal in WORLDS.items():
        for profile in PROFILES:
            for mode in MODES:
                active = mode == "NONE"
                a = ["2", "1", "1", "", "1", "1", "0"]
                b = ["4", "1", "3", "5", "2", "2", "1"] if active else a
                values = ",".join(x for pair in zip(a,b) for x in pair)
                rows.append(f"ARIA_PERSONAL_RECOVERY_V1,{world},{ordinal},{profile},{mode},8,{int(active)},{values}")
    return rows


class PersonalSessionReportTest(unittest.TestCase):
    def test_complete_matrix_preserves_null_onset_and_activation(self):
        result = aggregate(fixture())
        self.assertEqual(result["rows"], 105)
        clean = result["conditions"]["clean"]
        self.assertEqual(clean["pairs"], 15)
        self.assertEqual(clean["reference"]["relevant_exposures"], 30)
        self.assertEqual(clean["challenger"]["relevant_exposures"], 60)
        self.assertEqual(clean["reference"]["no_sustained_sessions"], 15)
        self.assertIsNone(clean["reference"]["mean_onset_index_among_sustained"])
        self.assertEqual(clean["sustained_gained"], 15)
        self.assertEqual(clean["challenger"]["mean_onset_index_among_sustained"], 5)
        self.assertIsNone(clean["mean_paired_onset_delta"])
        recovery = result["recovery"]
        self.assertEqual(recovery["recovery_active_pairs"], 10)
        self.assertEqual(recovery["recovery_promotions"], 10)
        self.assertEqual(recovery["relevance_wins_ties_losses"], [10, 20, 0])
        self.assertEqual(recovery["challenger"]["unseen_relevant_completed"], 10)

    def test_malformed_missing_duplicate_and_inactive_changes_rejected(self):
        rows = fixture()
        for invalid in (rows[:-1], rows + [rows[0]], [rows[0].replace(",4,1,3,5,", ",4,1,3,6,")] + rows[1:],
                        [rows[0].replace(",2,1,1,,", ",3,1,1,,")] + rows[1:],
                        [rows[0].replace(",2,2,1", ",2,2,3")] + rows[1:]):
            with self.assertRaises(ValueError):
                aggregate(invalid)
        index = next(i for i, row in enumerate(rows) if row.startswith("ARIA_PERSONAL_RECOVERY_V1") and ",NONE,8,1," in row)
        invalid = list(rows)
        invalid[index] = invalid[index].replace(",NONE,8,1,", ",NONE,8,0,")
        with self.assertRaises(ValueError):
            aggregate(invalid)

    def test_zero_onset_is_not_missing(self):
        a = (3, 3, 0, 0, 0, 0, 0)
        b = (3, 0, 3, 5, 0, 0, 0)
        result = summarize([(a,b,1)])
        self.assertEqual(result["both_sustained"], 1)
        self.assertEqual(result["reference"]["mean_onset_index_among_sustained"], 0)
        self.assertEqual(result["mean_paired_onset_delta"], 5)
        self.assertIsNone(result["reference"]["unseen_completion_rate"])


if __name__ == "__main__":
    unittest.main()

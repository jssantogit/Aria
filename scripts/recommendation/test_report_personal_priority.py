import unittest
from report_personal_priority import aggregate, KEYS, PROFILES, MODES


def fixture():
    result = []
    for w,o in sorted(KEYS):
        for profile in PROFILES:
            for mode in MODES:
                # 2 unseen targets, one improved from outside top ten and one lost.
                values = ["4","2","0","80","2","0","20.0",
                          "0.5","0.2","0.3","0.5","0.5","0.25","0.5","0.3","0.5",
                          "0","1","1","0","1","0","1"]
                result.append(f"ARIA_PERSONAL_PRIORITY_V1,{w},{o},{profile},{mode}," + ",".join(values))
    return result


class PersonalPriorityReportTest(unittest.TestCase):
    def test_complete_coverage_and_paired_metrics(self):
        result = aggregate(fixture())["overall"]
        self.assertEqual(result["cells"], 30)
        self.assertEqual(result["manual_choices"], 120)
        self.assertEqual(result["reordered_choices"], 60)
        self.assertEqual(result["offered_items"], 2400)
        self.assertEqual(result["target_coverage"], 1.0)
        self.assertEqual(result["unseen_choices"], 60)
        self.assertEqual(result["metrics"]["reference_hit"], 0.5)
        self.assertEqual(result["metrics"]["challenger_hit"], 0.5)
        self.assertEqual(result["metrics"]["reference_mrr"], 0.25)
        self.assertEqual(result["metrics"]["challenger_mrr"], 0.5)
        self.assertEqual(result["transitions"], [0,30,30,0,30,0,30])

    def test_duplicate_missing_and_changed_denominator(self):
        rows = fixture()
        for bad in (rows[:-1], rows+[rows[0]]):
            with self.assertRaises(ValueError):
                aggregate(bad)
        bad = rows[0].split(",")
        bad[11] = "21.0"
        with self.assertRaises(ValueError):
            aggregate([",".join(bad)]+rows[1:])

    def test_reject_malformed_counts_finite_metrics_and_unjustified_rank_change(self):
        rows = fixture()
        for edits in ({6:"0"}, {6:"1"}, {7:"4"}, {9:"3"}, {10:"2"},
                      {12:"NaN"}, {15:"0.9"}, {22:"0"}, {25:"0"},
                      {17:"0.9"}, {20:"0.1"}):
            with self.subTest(edits=edits), self.assertRaises(ValueError):
                cells = rows[0].split(",")
                for index,value in edits.items():
                    self.assertNotEqual(cells[index], value)
                    cells[index] = value
                aggregate([",".join(cells)]+rows[1:])

    def test_zero_choices_preserves_undefined_metrics(self):
        rows = fixture()
        empty = ["0","0","0","0","0","0",""]+[""]*9+["0"]*7
        result = aggregate([",".join(row.split(",")[:5]+empty) for row in rows])["overall"]
        self.assertIsNone(result["target_coverage"])
        self.assertIsNone(result["metrics"]["reference_hit"])
        self.assertIsNone(result["reorder_fraction"])


if __name__ == "__main__":
    unittest.main()

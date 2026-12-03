import unittest

from report_personal_opportunity import aggregate, parse, CONDITIONS


def row(condition, values=None):
    # Two promotions: a target at 120 moves to 5, another target at
    # 10 moves to 11, and six targets remain at 100.
    if values is None:
        values = [2, 200, 0, 0, 1, 1, 730, 616, 1, 1, 1, 6, 1]
    return ",".join(map(str, ["ARIA_PERSONAL_OPPORTUNITY_V1", 1, condition, 1024, 8, *values]))


class OpportunityReportTest(unittest.TestCase):
    def test_valid_matrix(self):
        rows = [row(c) if c != "ABSENT" else row(c, [0, 0, 0, 0, 0, 0, 800, 800, 0, 0, 0, 8, 0])
                for c in CONDITIONS]
        result = aggregate(rows)
        self.assertEqual(4, len(result["conditions"]))
        self.assertEqual(100, result["conditions"][0]["mean_promoted_from_rank"])
        self.assertEqual(77, result["conditions"][0]["projected_mean_unseen_rank"])
        self.assertEqual({"liked": 0, "disliked": 0, "unseeded_a": 1, "unseeded_b": 1},
                         result["conditions"][0]["promoted_style_counts"])
        self.assertIsNone(result["conditions"][-1]["mean_promoted_from_rank"])
        with self.assertRaises(ValueError):
            aggregate(rows[:-1])
        with self.assertRaises(ValueError):
            aggregate(rows + rows[:1])

    def test_rejects_displacement_and_missing_hits(self):
        for values in (
            [2, 200, 0, 0, 1, 1, 730, 615, 1, 1, 1, 6, 0],
            [2, 200, 0, 0, 1, 1, 730, 732, 1, 1, 0, 7, 1],
            [2, 20, 0, 0, 1, 1, 730, 616, 1, 1, 1, 6, 1],
            [2, 200, 0, 0, 1, 1, 730, 616, 1, 0, 1, 6, 1],
            [1, 80, 0, 0, 1, 0, 730, 616, 1, 2, 1, 7, 0],
            [2, 200, 1, 1, 0, 0, 730, 616, 1, 1, 1, 6, 1],
        ):
            with self.assertRaises(ValueError):
                parse(row("CLEAN", values))

    def test_absent_requires_no_promotion(self):
        with self.assertRaises(ValueError):
            parse(row("ABSENT"))


if __name__ == "__main__":
    unittest.main()

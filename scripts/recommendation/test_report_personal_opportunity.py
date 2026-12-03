import unittest

from report_personal_opportunity import aggregate, parse, CONDITIONS


def row(condition, values=None):
    # One target at 120 moves to 5; a second target at rank 9
    # moves to 10, and six targets remain at 100.
    if values is None:
        values = [1, 120, 0, 0, 1, 0, 730, 616, 1, 2, 1, 6, 1]
    return ",".join(map(str, ["ARIA_PERSONAL_OPPORTUNITY_V1", 1, condition, 1024, 8, *values]))


class OpportunityReportTest(unittest.TestCase):
    def test_valid_matrix(self):
        rows = [row(c) if c != "ABSENT" else row(c, [0, 0, 0, 0, 0, 0, 800, 800, 0, 0, 0, 8, 0])
                for c in CONDITIONS]
        result = aggregate(rows)
        self.assertEqual(4, len(result["conditions"]))
        self.assertEqual(120, result["conditions"][0]["mean_promoted_from_rank"])
        self.assertEqual(77, result["conditions"][0]["projected_mean_unseen_rank"])
        self.assertEqual({"liked": 0, "disliked": 0, "unseeded_a": 1, "unseeded_b": 0},
                         result["conditions"][0]["promoted_style_counts"])
        self.assertIsNone(result["conditions"][-1]["mean_promoted_from_rank"])
        with self.assertRaises(ValueError):
            aggregate(rows[:-1])
        with self.assertRaises(ValueError):
            aggregate(rows + rows[:1])

    def test_rejects_displacement_and_missing_hits(self):
        for values in (
            [1, 120, 0, 0, 1, 0, 730, 615, 1, 1, 1, 6, 0],
            [1, 120, 0, 0, 1, 0, 730, 732, 1, 1, 0, 7, 1],
            [1, 20, 0, 0, 1, 0, 730, 616, 1, 1, 1, 6, 1],
            [1, 120, 0, 0, 1, 0, 730, 616, 1, 0, 1, 6, 1],
            [1, 80, 0, 0, 1, 0, 730, 616, 1, 2, 1, 7, 0],
            [1, 120, 1, 0, 0, 0, 730, 616, 1, 1, 1, 6, 1],
        ):
            with self.assertRaises(ValueError):
                parse(row("CLEAN", values))

    def test_one_promotion_can_win_and_displace_another_target(self):
        parsed = parse(row("CLEAN"))
        self.assertEqual(1, parsed["promotions"])
        self.assertEqual(1, parsed["wins"])
        self.assertEqual(1, parsed["losses"])
        # If the displaced target was at rank 10 it falls out of top ten;
        # at rank 9 it moves to 10 and remains a top-ten hit.
        unchanged_hits = parse(row("CLEAN", [1, 120, 0, 0, 1, 0, 730, 616, 1, 1, 1, 6, 1]))
        self.assertEqual(0, unchanged_hits["projected_top10_hits"] - unchanged_hits["reference_top10_hits"])

    def test_absent_requires_no_promotion(self):
        with self.assertRaises(ValueError):
            parse(row("ABSENT"))


if __name__ == "__main__":
    unittest.main()

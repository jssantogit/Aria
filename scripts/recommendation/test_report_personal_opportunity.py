import unittest

from report_personal_opportunity import aggregate, parse, CONDITIONS


def row(condition, values=None):
    # One target at 120 moves to rank 5; seven other choices are unchanged.
    if values is None:
        values = [1, 120, 0, 0, 1, 0, 730, 615, 0, 1, 1, 7, 0]
    return ",".join(map(str, ["ARIA_PERSONAL_OPPORTUNITY_V1", 1, condition, 1024, 8, *values]))


class OpportunityReportTest(unittest.TestCase):
    def test_valid_matrix(self):
        rows = [row(c) if c != "ABSENT" else row(c, [0, 0, 0, 0, 0, 0, 800, 800, 0, 0, 0, 8, 0])
                for c in CONDITIONS]
        result = aggregate(rows)
        self.assertEqual(4, len(result["conditions"]))
        self.assertEqual(120, result["conditions"][0]["mean_promoted_from_rank"])
        self.assertEqual(76.875, result["conditions"][0]["projected_mean_unseen_rank"])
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

    def test_one_promotion_can_improve_or_displace_the_current_target(self):
        improved = parse(row("CLEAN"))
        self.assertEqual(1, improved["promotions"])
        self.assertEqual((1, 0), (improved["wins"], improved["losses"]))
        displaced = parse(row("CLEAN", [1, 120, 0, 0, 1, 0, 710, 711, 1, 0, 0, 7, 1]))
        self.assertEqual((0, 1), (displaced["wins"], displaced["losses"]))
        self.assertEqual(-1, displaced["projected_top10_hits"] - displaced["reference_top10_hits"])

    def test_absent_requires_no_promotion(self):
        with self.assertRaises(ValueError):
            parse(row("ABSENT"))


if __name__ == "__main__":
    unittest.main()

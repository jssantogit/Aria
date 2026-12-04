import unittest

from report_personal_polarity import aggregate, parse, POOLS


def row(label="LIKED_STYLE", before=150, after=120, hits_a=1, hits_b=1, wins=1, ties=1, losses=0):
    # e.g. 5,145 -> 5,115
    return ",".join(map(str, ["ARIA_PERSONAL_POLARITY_V1", 1, label, 384, 164, 2,
                              before, after, hits_a, hits_b, wins, ties, losses]))


class PolarityReportTest(unittest.TestCase):
    def test_matrix_and_counterexample(self):
        result = aggregate([row(), row("DISLIKED_STYLE", 120, 150, 1, 1, 0, 1, 1),
                            row("UNSEEDED_STYLE", 150, 150, 1, 1, 0, 2, 0)])
        self.assertEqual(6, result["choices"])
        self.assertEqual([15.0, -15.0, 0.0], [group["mean_rank_improvement"] for group in result["groups"]])

    def test_rejects_missing_duplicate_or_unknown_group(self):
        rows = [row(label) for label in POOLS]
        for bad in (rows[:-1], rows + [rows[0]], rows[:2] + [row("OTHER")]):
            with self.assertRaises(ValueError):
                aggregate(bad)

    def test_rejects_impossible_rank_sums_and_hits(self):
        for bad in (row(before=440), row(before=2, hits_a=0), row(after=21, hits_b=2),
                    row("UNSEEDED_STYLE", before=432, hits_a=0)):
            with self.assertRaises(ValueError):
                parse(bad)

    def test_rejects_impossible_transitions(self):
        for bad in (row(wins=2, ties=1), row(wins=0, ties=2), row(wins=0, ties=1, losses=1),
                    row(before=20, after=20, hits_a=2, hits_b=2, wins=2, ties=0)):
            with self.assertRaises(ValueError):
                parse(bad)


if __name__ == "__main__":
    unittest.main()

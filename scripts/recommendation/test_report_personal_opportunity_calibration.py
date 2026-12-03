import unittest

from report_personal_opportunity_calibration import aggregate, parse


def row(values=None):
    if values is None:
        values = [1, 120, 0, 0, 1, 0, 730, 615, 0, 1, 1, 7, 0,
                  80, 0, 0, 0, 79, 0, 1, 0]
    return ",".join(map(str, ["ARIA_PERSONAL_OPPORTUNITY_CAL_V1", 1, "CLEAN", 1024, 8, *values]))


class OpportunityCalibrationReportTest(unittest.TestCase):
    def test_valid_independent_calibration(self):
        result = aggregate([row()])
        report = result["result"]
        self.assertEqual(1, report["promotions"])
        self.assertEqual(120, report["mean_promoted_from_rank"])
        self.assertEqual(76.875, report["projected_mean_unseen_rank"])
        self.assertEqual([80, 0, 0, 0], report["reference_top10_style_slots"])
        self.assertEqual([79, 0, 1, 0], report["projected_top10_style_slots"])

    def test_one_promotion_can_only_improve_or_displace_its_own_target(self):
        displaced = parse(row([1, 120, 0, 0, 1, 0, 710, 711, 1, 0, 0, 7, 1,
                               80, 0, 0, 0, 79, 0, 1, 0]))
        self.assertEqual((0, 1), (displaced["wins"], displaced["losses"]))
        impossible = row([1, 120, 0, 0, 1, 0, 730, 616, 1, 1, 1, 6, 1,
                          80, 0, 0, 0, 79, 0, 1, 0])
        with self.assertRaises(ValueError):
            parse(impossible)

    def test_rejects_signed_promotion_or_exposure_reversal(self):
        for values in (
            [1, 120, 1, 0, 0, 0, 730, 615, 0, 1, 1, 7, 0, 80, 0, 0, 0, 79, 0, 1, 0],
            [1, 120, 0, 0, 1, 0, 730, 615, 0, 1, 1, 7, 0, 80, 0, 0, 0, 80, 0, 0, 0],
            [1, 120, 0, 0, 1, 0, 730, 615, 0, 1, 1, 7, 0, 80, 0, 0, 0, 78, 0, 2, 0],
        ):
            with self.assertRaises(ValueError):
                parse(row(values))

    def test_rejects_inconsistent_counts_and_rank_sums(self):
        for values in (
            [1, 10, 0, 0, 1, 0, 730, 615, 0, 1, 1, 7, 0, 80, 0, 0, 0, 79, 0, 1, 0],
            [1, 120, 0, 0, 1, 0, 730, 615, 0, 1, 0, 7, 0, 80, 0, 0, 0, 79, 0, 1, 0],
            [1, 120, 0, 0, 1, 0, 730, 615, 0, 1, 1, 7, 0, 80, 0, 0, 0, 79, 0, 0, 0],
            [0, 0, 0, 0, 0, 0, 730, 615, 0, 1, 1, 7, 0, 80, 0, 0, 0, 79, 0, 1, 0],
        ):
            with self.assertRaises(ValueError):
                parse(row(values))

    def test_requires_one_row(self):
        with self.assertRaises(ValueError):
            aggregate([])
        with self.assertRaises(ValueError):
            aggregate([row(), row()])


if __name__ == "__main__":
    unittest.main()

import unittest

from report_personal_opportunity_calibration import aggregate, parse


def row(values=None):
    # Captured contract shape: native reference, personalized ordering and
    # diagnostic projection each have their own rank sum and top-ten count.
    if values is None:
        values = [
            8, 1982, 0, 0, 0, 8,
            4321, 4143, 4145,
            0, 0, 0,
            0, 6, 2,
            0, 32, 24, 24,
            80, 0, 0, 0,
            72, 0, 0, 8,
        ]
    return ",".join(map(str, ["ARIA_PERSONAL_OPPORTUNITY_CAL_V2", 1, "CLEAN", 1024, 8, *values]))


class OpportunityCalibrationReportTest(unittest.TestCase):
    def test_valid_independent_calibration_keeps_three_rankings_separate(self):
        result = aggregate([row()])
        report = result["result"]
        self.assertEqual(8, report["promotions"])
        self.assertEqual(247.75, report["mean_promoted_from_rank"])
        self.assertEqual(540.125, report["native_reference_mean_unseen_rank"])
        self.assertEqual(517.875, report["personalized_mean_unseen_rank"])
        self.assertEqual(518.125, report["projected_mean_unseen_rank"])
        self.assertEqual(0, report["native_reference_top10_hits"])
        self.assertEqual(0, report["personalized_top10_hits"])
        self.assertEqual(0, report["projected_top10_hits"])
        self.assertEqual((0, 6, 2), (
            report["projection_wins"], report["projection_ties"], report["projection_losses"]
        ))
        self.assertEqual([80, 0, 0, 0], report["personalized_top10_style_slots"])
        self.assertEqual([72, 0, 0, 8], report["projected_top10_style_slots"])

    def test_projection_displacement_is_paired_against_personalized_order(self):
        values = [
            1, 120, 0, 0, 1, 0,
            730, 710, 711,
            0, 0, 0,
            0, 7, 1,
            80, 0, 0, 0,
            80, 0, 0, 0,
            79, 0, 1, 0,
        ]
        parsed = parse(row(values))
        self.assertEqual((0, 7, 1), (
            parsed["projection_wins"], parsed["projection_ties"], parsed["projection_losses"]
        ))
        impossible = values.copy()
        impossible[8] = 700
        with self.assertRaises(ValueError):
            parse(row(impossible))

    def test_rejects_signed_promotion_or_exposure_reversal(self):
        values = [
            1, 120, 0, 0, 0, 1,
            730, 730, 730,
            0, 0, 0,
            0, 8, 0,
            80, 0, 0, 0,
            80, 0, 0, 0,
            79, 0, 1, 0,
        ]
        signed = values.copy()
        signed[2] = 1
        with self.assertRaises(ValueError):
            parse(row(signed))
        reversed_exposure = values.copy()
        reversed_exposure[25] = 1
        with self.assertRaises(ValueError):
            parse(row(reversed_exposure))

    def test_rejects_inconsistent_counts_and_rank_sums(self):
        values = [
            1, 120, 0, 0, 0, 1,
            730, 730, 730,
            0, 0, 0,
            0, 8, 0,
            80, 0, 0, 0,
            80, 0, 0, 0,
            79, 0, 1, 0,
        ]
        bad_hits = values.copy()
        bad_hits[9] = 9
        bad_transition = values.copy()
        bad_transition[14] = 7
        bad_rank = values.copy()
        bad_rank[6] = 10
        for invalid in (bad_hits, bad_transition, bad_rank):
            with self.assertRaises(ValueError):
                parse(row(invalid))

    def test_requires_one_v2_row(self):
        with self.assertRaises(ValueError):
            aggregate([])
        with self.assertRaises(ValueError):
            aggregate([row(), row()])
        with self.assertRaises(ValueError):
            aggregate([row().replace("OPPORTUNITY_CAL_V2", "OPPORTUNITY_CAL_V1")])


if __name__ == "__main__":
    unittest.main()

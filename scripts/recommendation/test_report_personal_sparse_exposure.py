import unittest

from report_personal_sparse_exposure import aggregate, parse
from report_personal_sparse_noise import CONDITIONS
from test_report_personal_sparse_depth import matrix


def exposure(condition):
    unknown = {"CLEAN": 0, "SPARSE": 30, "NOISY": 20, "ABSENT": 80}[condition]
    baseline = [20, 20, 20, 20, 15, 15, unknown]
    personal = [60, 0, 10, 10, 20, 20, unknown] if condition == "CLEAN" else baseline
    return ",".join(map(str, ["ARIA_PERSONAL_SPARSE_EXPOSURE_V2", 2, condition, 1024, 8, 10] + baseline + personal))


def mutate(row, index, value):
    cells = row.split(",")
    cells[index] = str(value)
    return ",".join(cells)


class SparseExposureReportTest(unittest.TestCase):
    def test_reports_all_conditions_and_distinct_offers(self):
        result = aggregate(matrix() + [exposure(condition) for condition in CONDITIONS])
        self.assertEqual(4, len(result["exposure"]))
        clean = result["exposure"][0]
        self.assertEqual(60, clean["personal"]["positive_seed_style_slots"])
        self.assertEqual(65, clean["baseline"]["repeat_slots"])
        self.assertEqual(80, result["exposure"][-1]["personal"]["unknown_metadata_slots"])

    def test_invalid_exposure_denominator_and_counts(self):
        row = exposure("CLEAN")
        for index, value in ((4, 9), (5, 9), (6, 21), (10, 9), (11, 14), (12, 1), (19, -1)):
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse(mutate(row, index, value))

    def test_absent_control_requires_parity(self):
        row = exposure("ABSENT")
        row = mutate(mutate(row, 13, 21), 14, 19)
        with self.assertRaises(ValueError):
            parse(row)

    def test_rejects_duplicate_condition_and_changed_baseline(self):
        rows = [exposure(condition) for condition in CONDITIONS]
        with self.assertRaises(ValueError):
            aggregate(matrix() + rows[:-1] + [rows[0]])
        rows[1] = mutate(mutate(rows[1], 6, 21), 7, 19)
        parse(rows[1])
        with self.assertRaises(ValueError):
            aggregate(matrix() + rows)

    def test_target_hits_cannot_exceed_offered_slots(self):
        rows = [exposure(condition) for condition in CONDITIONS]
        rows[0] = mutate(mutate(rows[0], 13, 0), 14, 60)
        parse(rows[0])
        with self.assertRaises(ValueError):
            aggregate(matrix() + rows)


if __name__ == "__main__":
    unittest.main()

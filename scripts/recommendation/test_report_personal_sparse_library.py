import unittest
from report_personal_sparse_library import aggregate, parse, PREFIX, aggregate_controls, parse_control


def row():
    return (
        "ARIA_PERSONAL_SPARSE_LIBRARY_V1,1,4096,12,8,4,8,140,3956,48,400,16384,"
        "0.0029296875,0.0,1.0,0.0,0.2,0.0,0.3868528072345416,0,4,0,0,4,0,0"
    )


class PersonalSparseLibraryReportTest(unittest.TestCase):
    def test_accepts_exact_sparse_positive_control(self):
        result = aggregate(["noise", row()])["result"]
        self.assertEqual(result["catalog_recordings"], 4096)
        self.assertEqual(result["history_events"], 12)
        self.assertEqual(result["metadata_ids_read"], 16384)
        self.assertEqual(result["baseline"]["hit_at_10"], 0.0)
        self.assertEqual(result["personal"]["hit_at_10"], 1.0)
        self.assertEqual(result["transitions"]["gained_hit"], 4)

    def test_rejects_missing_duplicate_and_wrong_version(self):
        with self.assertRaises(ValueError):
            aggregate(["no metrics"])
        with self.assertRaises(ValueError):
            aggregate([row(), row()])
        cells = row().split(",")
        cells[1] = "2"
        with self.assertRaises(ValueError):
            parse(",".join(cells))

    def test_rejects_incomplete_batches_and_wrong_sparse_denominator(self):
        for index, value in ((9, "47"), (10, "401"), (11, "16383"), (12, "0.01")):
            cells = row().split(",")
            cells[index] = value
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse(",".join(cells))

    def test_rejects_plausible_but_impossible_joint_rank_metrics(self):
        cells = row().split(",")
        # These values pass range and ordering checks but cannot come
        # from four top-ten ranks.
        for index, value in ((16, "0.01"), (18, "0.35")):
            mutated = cells.copy()
            mutated[index] = value
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse(",".join(mutated))

    def test_rejects_positive_control_with_impossible_paired_wins(self):
        cells = row().split(",")
        cells[23:26] = ["3", "1", "0"]
        with self.assertRaises(ValueError):
            parse(",".join(cells))

    def test_rejects_nonfinite_metrics_and_inconsistent_transitions(self):
        for index, value in ((13, "NaN"), (14, "0.5"), (19, "1"), (20, "3"), (24, "1")):
            cells = row().split(",")
            cells[index] = value
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse(",".join(cells))

    def test_controls_require_both_conditions_and_accept_no_gain(self):
        absent = "ARIA_PERSONAL_SPARSE_CONTROL_V1,ABSENT,4096,4,0,0,0,0,0,0,0,0,0,0,4,0,4,0"
        crowded = absent.replace("ABSENT,4096,4,0", "CROWDED,4096,4,128")
        result = aggregate_controls([row(), absent, crowded])
        self.assertEqual(set(result["controls"]), {"ABSENT", "CROWDED"})
        self.assertEqual(result["controls"]["CROWDED"]["personal"]["hit_at_10"], 0)
        for rows in ([row(), absent], [row(), crowded], [row(), absent, crowded, crowded]):
            with self.assertRaises(ValueError):
                aggregate_controls(rows)

    def test_controls_reject_impossible_rank_transitions(self):
        valid = "ARIA_PERSONAL_SPARSE_CONTROL_V1,CROWDED,4096,4,128,0,1,0,0.2,0,0.3868528072345416,0,4,0,0,4,0,0"
        self.assertEqual(parse_control(valid)["transitions"]["gained_hit"], 4)
        for index, value in ((4, "127"), (8, "0.01"), (9, "NaN"), (10, "0.25"), (15, "3"), (16, "1")):
            cells = valid.split(",")
            cells[index] = value
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse_control(",".join(cells))
        with self.assertRaises(ValueError):
            parse_control(valid.replace("CROWDED,4096,4,128", "ABSENT,4096,4,0"))

    def test_crowded_control_accepts_regression_without_inventing_negative_labels(self):
        regressed = "ARIA_PERSONAL_SPARSE_CONTROL_V1,CROWDED,4096,4,128,1,0,0.2,0,0.3868528072345416,0,0,0,4,0,0,0,4"
        result = parse_control(regressed)
        self.assertEqual(result["transitions"]["lost_hit"], 4)
        self.assertEqual(result["transitions"]["rank_losses"], 4)


if __name__ == "__main__":
    unittest.main()

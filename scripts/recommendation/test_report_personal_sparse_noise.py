import unittest

from report_personal_sparse_noise import aggregate, parse


def row(condition="CLEAN", changed=True):
    usable = {"CLEAN": 1024, "SPARSE": 200, "NOISY": 700, "ABSENT": 0}[condition]
    donor_only = 8 if condition == "ABSENT" else 0
    changed = changed and condition != "ABSENT"
    reads = donor_only * 8 + (8 - donor_only) * 1024
    values = [
        "ARIA_PERSONAL_SPARSE_NOISE_V2", 2, condition, 1024, 16, 8, 8,
        usable, reads, donor_only,
        0, 0.125 if changed else 0,
        0, 0.125 if changed else 0,
        0, 0.125 if changed else 0,
        4, 0, int(changed), 4, 0, 0,
        0, int(changed), 0, 8 - int(changed), int(changed), 8 - int(changed), 0,
    ]
    return ",".join(map(str, values))


def mutate(line, index, value):
    cells = line.split(",")
    cells[index] = str(value)
    return ",".join(cells)


class SparseNoiseReportTest(unittest.TestCase):
    def test_complete_matrix_and_no_winner_requirement(self):
        rows = [row("CLEAN"), row("SPARSE", False), row("NOISY", False), row("ABSENT")]
        result = aggregate(rows)
        self.assertEqual(4, len(result["conditions"]))
        self.assertEqual(64, result["conditions"][-1]["metadata_ids_read"])
        self.assertEqual(1, result["conditions"][0]["personal"]["seeded_style_hits"])
        self.assertEqual(0, result["conditions"][1]["transitions"]["rank_wins"])

    def test_rejects_duplicate_or_missing_conditions(self):
        rows = [row("CLEAN"), row("SPARSE"), row("NOISY"), row("ABSENT")]
        for bad in (rows[:-1], rows + [rows[0]], rows[:3] + [rows[0]]):
            with self.assertRaises(ValueError):
                aggregate(bad)

    def test_rejects_wrong_reads_and_nonfinite_metrics(self):
        for index, value in ((8, 8191), (11, "nan"), (13, "inf"), (15, 0.1234), (16, 5), (18, 2), (26, 0)):
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse(mutate(row(), index, value))

    def test_rejects_impossible_paired_counts(self):
        # A gained top-ten hit must be a win, not a tie.
        line = mutate(mutate(row(), 26, 0), 27, 8)
        with self.assertRaises(ValueError):
            parse(line)

    def test_absent_requires_parity(self):
        with self.assertRaises(ValueError):
            parse(mutate(row("ABSENT"), 9, 7))
        absent_with_gain = mutate(mutate(mutate(row(), 2, "ABSENT"), 7, 0), 8, 64)
        absent_with_gain = mutate(absent_with_gain, 9, 8)
        with self.assertRaises(ValueError):
            parse(absent_with_gain)

    def test_rejects_changed_baseline_across_conditions(self):
        # Valid NOISY row, but both arms hit one target unlike other baselines.
        cells = row("NOISY").split(",")
        for i in (10, 11, 12, 13, 14, 15):
            cells[i] = "0.125"
        cells[17] = cells[18] = "1"
        cells[22:29] = ["1", "0", "0", "7", "0", "8", "0"]
        noisy = ",".join(cells)
        parse(noisy)
        with self.assertRaises(ValueError):
            aggregate([row("CLEAN"), row("SPARSE"), noisy, row("ABSENT")])


if __name__ == "__main__":
    unittest.main()

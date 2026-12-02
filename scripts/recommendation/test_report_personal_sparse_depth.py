import unittest

from report_personal_sparse_depth import aggregate, parse, CONDITIONS, STRATA
from test_report_personal_sparse_noise import row as top10_row


def depth(condition, stratum):
    improved = condition == "CLEAN" and stratum == "SEEDED_STYLE"
    # Four baseline misses at ranks 200, 300, 400, 500.
    # Clean seeded alternative: 1, 100, 400, 500.
    values = [
        "ARIA_PERSONAL_SPARSE_DEPTH_V2", 2, condition, stratum, 1024, 4,
        1400, 1001 if improved else 1400,
        0, int(improved), 0, 2 if improved else 0,
        2 if improved else 0, 2 if improved else 4, 0,
    ]
    return ",".join(map(str, values))


def matrix():
    return [top10_row(condition, condition == "CLEAN") for condition in CONDITIONS] + [
        depth(condition, stratum) for condition in CONDITIONS for stratum in STRATA
    ]


def mutate(line, index, value):
    cells = line.split(",")
    cells[index] = str(value)
    return ",".join(cells)


class SparseDepthReportTest(unittest.TestCase):
    def test_complete_matrix_preserves_beyond_top10_movement(self):
        result = aggregate(matrix())
        self.assertEqual(8, len(result["depth"]))
        first = result["depth"][0]
        self.assertEqual(350.0, first["baseline"]["mean_rank"])
        self.assertEqual(250.25, first["personal"]["mean_rank"])
        self.assertEqual(99.75, first["mean_rank_improvement"])
        self.assertEqual(2, first["transitions"]["wins"])
        self.assertEqual(1, result["top10_report"]["conditions"][0]["transitions"]["rank_wins"])

    def test_rejects_missing_duplicate_or_invalid_rows(self):
        rows = matrix()
        for bad in (rows[:-1], rows + [rows[-1]], rows[:4] + rows[5:] + [rows[-1]]):
            with self.assertRaises(ValueError):
                aggregate(bad)
        for index, value in ((4, 1023), (5, 5), (6, 1), (7, 4096), (8, 2), (11, 5), (12, 0)):
            with self.subTest(index=index), self.assertRaises(ValueError):
                parse(mutate(rows[4], index, value))

    def test_rejects_impossible_full_rank_delta(self):
        line = depth("SPARSE", "SEEDED_STYLE")
        with self.assertRaises(ValueError):
            parse(mutate(line, 7, 1401))

    def test_rejects_absent_nonparity(self):
        line = depth("ABSENT", "SEEDED_STYLE")
        line = mutate(mutate(mutate(line, 7, 1399), 12, 1), 13, 3)
        with self.assertRaises(ValueError):
            parse(line)

    def test_rejects_inconsistent_top10_stratum(self):
        rows = matrix()
        rows[4] = mutate(rows[4], 9, 0)
        parse(rows[4])
        with self.assertRaises(ValueError):
            aggregate(rows)

    def test_rejects_changed_baseline(self):
        rows = matrix()
        rows[6] = mutate(mutate(rows[6], 6, 1401), 7, 1401)
        parse(rows[6])
        with self.assertRaises(ValueError):
            aggregate(rows)


if __name__ == "__main__":
    unittest.main()

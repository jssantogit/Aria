import csv
import io
import unittest

from benchmark_fma_features import EXPECTED, SELECTED, MEAN_DIMENSIONS, evaluate, read_features


def feature_csv(rows):
    keys = sorted(EXPECTED)
    stream = io.StringIO(newline="")
    writer = csv.writer(stream)
    for index, name in enumerate(("feature", "statistics", "number")):
        writer.writerow([name] + [key[index] for key in keys])
    writer.writerow(["track_id"] + [""] * len(keys))
    for track, overrides in rows:
        writer.writerow([str(track)] + [overrides.get(key, "1.0") for key in keys])
    stream.seek(0)
    return stream


def fixture():
    candidates, features = {}, {}
    for i in range(1, 13):
        genre = "Rock" if i <= 6 else "Electronic"
        artist = (i - 1) // 3 + 1
        candidates[i] = ("CALIBRATION", artist, f"artist {artist}", genre)
        features[i] = tuple((0 if i <= 6 else 100) + 0.1 * i + 0.01 * j for j in range(len(SELECTED)))
    candidates[13] = ("VALIDATION", 5, "query artist", "Rock")
    candidates[14] = ("VALIDATION", 6, "unsupported artist", "Pop")
    candidates[15] = ("VALIDATION", 7, "missing artist", "Rock")
    features[13] = tuple(0.3 + 0.01 * j for j in range(len(SELECTED)))
    features[14] = tuple(10000.0 + 0.01 * j for j in range(len(SELECTED)))
    return candidates, features


class FmaFeatureBenchmarkTest(unittest.TestCase):
    def test_exact_feature_header_and_candidate_only_numeric_reads(self):
        candidates = {1: None, 2: None, 3: None, 4: None}
        stream = feature_csv([(1, {}), (2, {SELECTED[0]: "NaN"}),
                              (3, {SELECTED[MEAN_DIMENSIONS]: "-1"}),
                              (99, {SELECTED[0]: "sealed nonnumeric value"})])
        features, missing = read_features(stream, candidates)
        self.assertEqual(features, {1: (1.0,) * len(SELECTED)})
        self.assertEqual(missing, {"invalid_feature_rows": 2, "missing_feature_rows": 1})
        self.assertEqual(len(SELECTED), 64)
        with self.assertRaises(ValueError):
            read_features(feature_csv([(1, {}), (1, {})]), candidates)
        with self.assertRaises(ValueError):
            read_features(io.StringIO("bad\nheader\nnumber\ntrack_id\n"), candidates)

    def test_retrieval_matches_support_and_separates_genre_abstentions(self):
        candidates, features = fixture()
        result = evaluate(candidates, features)
        self.assertEqual(result["status"], "SEMANTIC_RETRIEVAL_ONLY")
        self.assertEqual(result["donors"], 12)
        self.assertEqual(result["queries_with_features"], 2)
        self.assertEqual(result["validation_missing_features"], 1)
        self.assertEqual(result["unsupported_genres"], {"Pop": 1})
        self.assertEqual(result["overall"]["queries"], 1)
        self.assertEqual(result["mean_dimensions"], 32)
        self.assertEqual(result["mean_std_dimensions"], 64)
        self.assertAlmostEqual(result["overall"]["mean"]["precision_at_10"], 0.6)
        self.assertAlmostEqual(result["overall"]["mean_std"]["ndcg_at_10"], 1.0)
        self.assertAlmostEqual(result["overall"]["uniform"]["precision_at_10"], 0.5)
        self.assertEqual(result["ndcg_wins_ties_losses_mean_std"], [0, 1, 0])
        self.assertNotIn("query artist", str(result))
        self.assertNotIn("unsupported artist", str(result))
        # A validation outlier must not affect another query's scaling or ranking.
        only = {i: c for i, c in candidates.items() if i != 14}
        without = evaluate(only, {i: v for i, v in features.items() if i != 14})
        self.assertEqual(without["overall"], result["overall"])

    def test_artist_overlap_invalid_feature_and_insufficient_donors(self):
        candidates, features = fixture()
        for overlap in (("VALIDATION", 1, "other alias", "Rock"),
                        ("VALIDATION", 99, "artist 1", "Rock")):
            with self.assertRaises(ValueError):
                evaluate({**candidates, 13: overlap}, features)
        with self.assertRaises(ValueError):
            evaluate(candidates, {**features, 13: (float("nan"),) * len(SELECTED)})
        with self.assertRaises(ValueError):
            evaluate(candidates, {**features, 99: (1.0,) * len(SELECTED)})
        self.assertEqual(evaluate(candidates, {13: features[13]})["status"], "INSUFFICIENT_CALIBRATION")
        self.assertEqual(evaluate(candidates, {i: (1.0,) * len(SELECTED) for i in features})["status"],
                         "INSUFFICIENT_FEATURE_VARIANCE")


if __name__ == "__main__":
    unittest.main()

import unittest
from uuid import UUID
from aria_popularity_history import growth


def snapshot(time, counts):
    return dict(scope="aria_recording_popularity_v1", generation="g", genre_pin="p",
                native_observed_at=time, observed_at=time,
                rows=[dict(recording_mbid=str(UUID(int=i)), spotify_plays=n)
                      for i, n in enumerate(counts, 1) if n is not None])


class HistoryTest(unittest.TestCase):
    def test_missing_unchanged_and_reset_counts_are_distinct(self):
        old = snapshot(1, [10, 20, 30, None, 40])
        new = snapshot(86401, [10, 21, 1, 7, None])
        scores, coverage = growth(old, new)
        s = coverage["spotify_plays"]
        self.assertEqual((s["previous"], s["current"], s["overlap"]), (4, 4, 3))
        self.assertEqual((s["unchanged"], s["rising"], s["excluded"]), (1, 1, 1))
        self.assertEqual(coverage["ams"]["unchanged"], 0)
        self.assertEqual(set(scores), {str(UUID(int=i)) for i in (1, 2)})

    def test_flat_batch_and_short_interval_do_not_create_rankings(self):
        old = snapshot(1, [5, 10])
        scores, coverage = growth(old, snapshot(86401, [5, 10]))
        self.assertEqual(scores, {})
        self.assertEqual(coverage["spotify_plays"]["unchanged"], 2)
        self.assertEqual(growth(old, snapshot(86400, [7, 11])), ({}, {}))


if __name__ == "__main__":
    unittest.main()

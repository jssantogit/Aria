import io
import unittest
from aria_index_catalog_depth_study import tally

class DepthStudyTest(unittest.TestCase):
    def test_positive_and_strong_are_separate(self):
        data = b"1\t10\t3\tdate\n2\t10\t1\tdate\n3\t10\t0\tdate\n4\t10\t-2\tdate\n5\t11\t5\tdate\n"
        positive, strong = tally(io.BytesIO(data), "artist_tag", {10:"prog"})
        self.assertEqual(positive, {10:2})
        self.assertEqual(strong, {10:1})

    def test_schema_mismatch_is_rejected(self):
        with self.assertRaises(ValueError):
            tally(io.BytesIO(b"1\t10\t3\n"), "release_group_tag", {10:"prog"})

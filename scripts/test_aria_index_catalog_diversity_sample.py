import unittest
from aria_index_catalog_diversity_sample import choose, eligible_options
from aria_index_catalog_corroboration import BITS


class DiversitySampleTest(unittest.TestCase):
    def test_distinct_leads_and_groups_deterministic(self):
        options = [("a", 1, {10}), ("b", 1, {11}), ("c", 2, {10}),
                   ("d", 3, {12}), ("e", 4, {13})]
        selected, artists, groups = choose("djent", options, 3)
        self.assertEqual((len(selected), artists, groups), (3, 3, 3))
        self.assertEqual(choose("djent", list(reversed(options)), 3), (selected, artists, groups))

    def test_group_conflicts_and_missing_lead_excluded(self):
        bit = BITS["djent"]
        recordings = {1: ("a", 1, bit), 2: ("b", 2, bit), 3: ("c", 3, bit)}
        joined = [(1, 10, 0), (1, 11, bit), (2, 12, 0), (3, 13, 0)]
        self.assertEqual(eligible_options(recordings, {1: 100, 2: 200}, joined)["djent"],
                         [("b", 200, {12})])


if __name__ == "__main__":
    unittest.main()

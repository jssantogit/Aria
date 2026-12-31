import unittest
from aria_index_catalog_expansion_pilot import evidence, select_artists, invert

class ExpansionTest(unittest.TestCase):
    def test_evidence_distinct(self):
        self.assertEqual(evidence(2,True),"direct_and_credit")
        self.assertEqual(evidence(1,False),"direct_only")
        self.assertEqual(evidence(0,True),"credit_only_candidate")
        self.assertEqual(evidence(-2,True),"credit_conflicting")
        self.assertIsNone(evidence(0,False))

    def test_artist_limit_and_ties(self):
        self.assertEqual(select_artists({2:3, 1:3, 3:2, 4:-1},2), {1,2})

    def test_cross_route_provenance(self):
        self.assertEqual(invert({"a":{1,2},"b":{2}})[2], {"a","b"})

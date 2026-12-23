import unittest
from aria_index_catalog_validation_sample import strata, offer, select_samples, BITS

class SampleTest(unittest.TestCase):
    def test_evidence(self):
        b=BITS["djent"]
        self.assertEqual(strata((b,0,0),b,0,0),"A")
        self.assertEqual(strata((0,b,0),b,b,0),"B")
        self.assertEqual(strata((0,b,0),b,0,0),"C")
        self.assertIsNone(strata((b,0,0),b,b,b))
        self.assertIsNone(strata((0,0,b),b,0,0))
    def test_stable_sample_and_cap(self):
        a,b=[],[]
        for i in range(1,51): offer(a,12,"djent","C",str(i),i)
        for i in reversed(range(1,51)): offer(b,12,"djent","C",str(i),i)
        self.assertEqual(sorted(a),sorted(b))
        self.assertEqual(len(a),12)
    def test_unique_recordings_and_negative_exclusion(self):
        b=BITS["djent"]
        sample,pop=select_samples({1:(0,b,0),2:(0,b,0),3:(b,0,0)},
            {1:"a",2:"b",3:"c"},[(1,b,0),(1,b,0),(2,b,b),(3,0,0)])
        self.assertEqual(pop[("djent","B")],1)
        self.assertEqual(pop[("djent","A")],1)
        self.assertEqual({r["mbid"] for r in sample},{"a","c"})

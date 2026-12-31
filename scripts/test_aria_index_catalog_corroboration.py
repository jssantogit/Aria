import sqlite3
import unittest
from aria_index_catalog_corroboration import BITS, SCHEMA, JOIN, joined_evidence, recording_buckets, report_counts

class CorroborationTest(unittest.TestCase):
    def test_separates_negative_recording_from_credit_only(self):
        a,b,c = 1,2,4
        self.assertEqual(recording_buckets(a,b,a|b|c),(a,c,b))

    def test_distinct_official_membership_and_mixed_evidence(self):
        b = BITS["djent"]
        with sqlite3.connect(":memory:") as db:
            db.executescript(SCHEMA)
            db.executemany("INSERT INTO rg VALUES (?,?,?)",[(1,b,0),(2,0,b),(3,0,0)])
            db.executemany("INSERT INTO edition VALUES (?,?)",[(1,1),(2,2),(3,3)])
            db.executemany("INSERT INTO medium VALUES (?,?)",[(1,1),(2,1),(3,2),(4,3),(5,99)])
            db.executemany("INSERT INTO audio_link VALUES (?,?)",[(1,1),(1,2),(1,3),(2,1),(3,4),(4,5)])
            candidates = {i:(0,b,0) for i in range(1,6)}
            counts = report_counts(candidates, db.execute(JOIN))["djent"]["credit_only"]
        self.assertEqual(counts["pre_eligibility"],5)
        self.assertEqual(counts["mixed_group_votes"],1)
        self.assertEqual(counts["positive_group_vote"],1)
        self.assertEqual(counts["no_group_vote"],1)
        self.assertEqual(counts["no_eligible_official_audio"],2)

    def test_group_tag_does_not_cross_genres(self):
        a,b = BITS["djent"], BITS["v-pop"]
        result = report_counts({1:(0,a|b,0)}, [(1,a,b)])
        self.assertEqual(result["djent"]["credit_only"]["positive_group_vote"],1)
        self.assertEqual(result["v-pop"]["credit_only"]["negative_group_vote"],1)

    def test_empty_join(self):
        self.assertEqual(list(joined_evidence([])),[])

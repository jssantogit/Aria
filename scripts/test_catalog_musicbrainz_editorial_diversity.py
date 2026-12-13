import sqlite3
import unittest
from catalog_musicbrainz_editorial_diversity import diversity,evaluate

class EditorialDiversityTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
        CREATE TABLE tag(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE fast_association(tag INTEGER,votes INTEGER,recording INTEGER,artist_credit INTEGER);
        CREATE TABLE artist_credit_name(artist_credit INTEGER,position INTEGER,artist INTEGER);
        CREATE TABLE artist(id INTEGER PRIMARY KEY,gid TEXT);
        INSERT INTO tag VALUES(1,'jazz fusion');
        INSERT INTO artist VALUES(1,'a'),(2,'b'),(3,'c'),(4,'a');
        INSERT INTO artist_credit_name VALUES(1,0,1),(1,1,4),(1,2,2),(2,0,1),(3,0,3);
        INSERT INTO fast_association VALUES(1,3,100,1),(1,2,101,2),(1,1,102,3);
        """)

    def test_counts_distinct_identities_and_overlapping_credits(self):
        self.assertEqual({"recordings":3,"distinct_artists":3,"max_recordings_per_artist":2,
                          "largest_artist_share":0.666667},diversity(self.db,"jazz fusion",1,3))
        self.assertEqual(2,diversity(self.db,"jazz fusion",2,2)["distinct_artists"])
        self.assertIsNone(diversity(self.db,"missing",1,0)["largest_artist_share"])
        with self.assertRaisesRegex(ValueError,"candidate accounting"):
            diversity(self.db,"jazz fusion",1,4)

    def test_unmatched_is_unknown_not_empty_and_overflow_is_measured(self):
        inventory={"snapshot":"20261210-162346","categories":[
            {"route":"jazz fusion","evidence_status":"exact_official","mbid":"x",
             "mb_query_candidate":"jazz fusion","eligible_two_or_more":2,
             "capacity":{"status":"tie_overflow","cutoff_votes":1,"complete_tier_candidates":3}},
            {"route":"unmatched","evidence_status":"unmatched_in_snapshot","mbid":None},
        ]}
        result=evaluate(self.db,inventory)
        first,second=result["categories"]
        self.assertEqual(3,first["complete_tier"]["distinct_artists"])
        self.assertEqual(2,first["multi_vote_pool"]["distinct_artists"])
        self.assertFalse(first["artist_floor_8_possible"])
        self.assertIsNone(second["complete_tier"])
        self.assertEqual(0,result["shards_approved"])

if __name__=="__main__":
    unittest.main()

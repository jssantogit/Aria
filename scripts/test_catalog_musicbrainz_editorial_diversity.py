import sqlite3
import unittest
from catalog_musicbrainz_editorial_diversity import diversity,release_group_diversity,evaluate,choose_target,overflow_recovery_tiers,EXPANDED_CAP

class EditorialDiversityTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
        CREATE TABLE tag(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE fast_association(tag INTEGER,votes INTEGER,recording INTEGER,artist_credit INTEGER);
        CREATE TABLE artist_credit_name(artist_credit INTEGER,position INTEGER,artist INTEGER);
        CREATE TABLE artist(id INTEGER PRIMARY KEY,gid TEXT);
        CREATE TABLE recording_release_group(recording INTEGER,release_group INTEGER,primary_type TEXT,PRIMARY KEY(recording,release_group));
        CREATE TABLE track(recording INTEGER,medium INTEGER,position INTEGER,is_data_track INTEGER);
        CREATE TABLE medium(id INTEGER PRIMARY KEY,release INTEGER);
        CREATE TABLE "release"(id INTEGER PRIMARY KEY,status INTEGER,release_group INTEGER);
        CREATE TABLE release_status(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE release_group(id INTEGER PRIMARY KEY,type INTEGER);
        CREATE TABLE release_group_primary_type(id INTEGER PRIMARY KEY,name TEXT);
        INSERT INTO tag VALUES(1,'jazz fusion');
        INSERT INTO artist VALUES(1,'a'),(2,'b'),(3,'c'),(4,'a'),(5,'d');
        INSERT INTO artist_credit_name VALUES(1,0,1),(1,1,4),(1,2,2),(2,0,1),(3,0,3),(4,0,5);
        INSERT INTO fast_association VALUES(1,3,100,1),(1,2,101,2),(1,1,102,3),(1,1,103,4);
        INSERT INTO release_status VALUES(1,'Official'),(2,'Bootleg');
        INSERT INTO release_group_primary_type VALUES(1,'Album'),(2,'EP'),(3,'Single'),(4,'Other');
        INSERT INTO release_group VALUES(30,1),(31,2),(32,3),(33,1),(34,4);
        INSERT INTO "release" VALUES(20,1,30),(21,1,31),(22,1,30),(23,1,32),
            (24,1,33),(25,2,34);
        INSERT INTO medium VALUES(10,20),(11,21),(12,22),(13,23),(14,24),(15,25);
        INSERT INTO track VALUES(100,10,1,0),(101,11,1,0),(102,12,1,0),
            (103,13,1,0),(100,14,2,0),(103,15,1,0),(103,15,0,0),(103,15,2,1);
        INSERT INTO recording_release_group VALUES(100,30,'Album'),(101,31,'EP'),(102,30,'Album'),(103,32,'Single'),(100,33,'Album');
        """)

    def test_counts_distinct_identities_and_overlapping_credits(self):
        self.assertEqual({"recordings":4,"distinct_artists":4,"max_recordings_per_artist":2,
                          "largest_artist_share":0.5},diversity(self.db,"jazz fusion",1,4))
        self.assertEqual(2,diversity(self.db,"jazz fusion",2,2)["distinct_artists"])
        self.assertIsNone(diversity(self.db,"missing",1,0)["largest_artist_share"])
        with self.assertRaisesRegex(ValueError,"candidate accounting"):
            diversity(self.db,"jazz fusion",1,5)

    def test_release_group_metrics_count_album_ep_single_and_deduplicate_mediums(self):
        result=release_group_diversity(self.db,"jazz fusion",1,4)
        self.assertEqual(4,result["recordings"])
        self.assertEqual(5,result["release_group_memberships"])
        self.assertEqual(4,result["distinct_release_groups"])
        self.assertEqual((2,1,1),(result["distinct_album_groups"],
            result["distinct_ep_groups"],result["distinct_single_groups"]))
        self.assertEqual(2,result["recordings_with_album_group"])
        self.assertEqual(0.5,result["album_recording_coverage"])
        self.assertEqual(2,result["max_release_groups_per_recording"])
        self.assertEqual(2,result["max_recordings_per_release_group"])
        self.assertEqual(0.5,result["largest_release_group_share"])
        self.assertEqual(0.5,result["largest_album_group_share"])
        self.assertEqual(1.25,result["mean_release_groups_per_recording"])

    def test_release_group_metrics_use_the_same_vote_tier_and_fail_closed_on_missing_membership(self):
        self.assertEqual(3,release_group_diversity(self.db,"jazz fusion",2,2)["release_group_memberships"])
        self.db.execute("DELETE FROM recording_release_group WHERE recording=103")
        with self.assertRaisesRegex(ValueError,"release-group coverage"):
            release_group_diversity(self.db,"jazz fusion",1,4)

    def test_album_free_tier_reports_no_album_concentration(self):
        self.db.execute("UPDATE recording_release_group SET primary_type='EP' WHERE primary_type='Album'")
        result=release_group_diversity(self.db,"jazz fusion",1,4)
        self.assertEqual(0,result["distinct_album_groups"])
        self.assertIsNone(result["largest_album_group_share"])
        self.assertEqual(0.0,result["album_recording_coverage"])

    def test_all_supported_target_tiers_are_measured_without_approving_shards(self):
        tiers=[]
        for target in (12,24,48,96):
            tiers.append({"tag":"jazz fusion","target":target,"cap":1024,
                "status":"underfilled","eligible_pool":4,"complete_tier_candidates":4,
                "cutoff_votes":None,"strictly_above_cutoff":None,"tied_at_cutoff":None})
        capacity={"capacity":tiers}
        inventory={"snapshot":"20261210-162346","categories":[
            {"route":"jazz fusion","evidence_status":"exact_official","mbid":"x",
             "mb_query_candidate":"jazz fusion","eligible_two_or_more":2},
            {"route":"unmatched","evidence_status":"unmatched_in_snapshot","mbid":None},
        ]}
        result=evaluate(self.db,inventory,capacity)
        first,second=result["categories"]
        self.assertEqual(4,first["tiers"]["12"]["diversity"]["distinct_artists"])
        self.assertEqual(4,first["tiers"]["96"]["diversity"]["recordings"])
        self.assertEqual(2,first["multi_vote_pool"]["distinct_artists"])
        self.assertFalse(first["artist_floor_8_possible"])
        self.assertIsNone(second["tiers"])
        self.assertEqual(0,result["shards_approved"])
        self.assertEqual(4,first["tiers"]["12"]["release_group_diversity"]["recordings"])
        self.assertEqual(2,first["tiers"]["12"]["release_group_diversity"]["distinct_album_groups"])
        self.assertEqual(1,result["summary_by_target"]["12"]["matched_categories"])
        self.assertEqual(0,result["summary_by_target"]["12"]["at_least_8_release_groups"])
        self.assertEqual(1,result["summary_by_target"]["48"]["underfilled"])
        self.assertEqual(0,result["summary_by_target"]["48"]["tie_overflow"])

    def test_adaptive_target_prefers_smallest_pool_reaching_artist_floor(self):
        tiers={
            "12":{"status":"fits","complete_tier_candidates":15,"diversity":{"distinct_artists":3}},
            "24":{"status":"fits","complete_tier_candidates":27,"diversity":{"distinct_artists":8}},
            "48":{"status":"fits","complete_tier_candidates":55,"diversity":{"distinct_artists":14}},
            "96":{"status":"fits","complete_tier_candidates":105,"diversity":{"distinct_artists":21}},
        }
        self.assertEqual((24,"artist_floor"),choose_target(tiers))

    def test_adaptive_target_uses_largest_fitting_pool_when_floor_unavailable(self):
        tiers={
            "12":{"status":"fits","complete_tier_candidates":15,"diversity":{"distinct_artists":3}},
            "24":{"status":"fits","complete_tier_candidates":27,"diversity":{"distinct_artists":4}},
            "48":{"status":"tie_overflow","complete_tier_candidates":1400,"diversity":{"distinct_artists":20}},
            "96":{"status":"tie_overflow","complete_tier_candidates":1800,"diversity":{"distinct_artists":24}},
        }
        self.assertEqual((24,"best_effort_largest_pool"),choose_target(tiers))

    def test_adaptive_target_keeps_underfilled_pool_small_and_skips_empty(self):
        tiers={
            "12":{"status":"underfilled","complete_tier_candidates":10,"diversity":{"distinct_artists":6}},
            "24":{"status":"underfilled","complete_tier_candidates":10,"diversity":{"distinct_artists":6}},
            "48":{"status":"underfilled","complete_tier_candidates":10,"diversity":{"distinct_artists":6}},
            "96":{"status":"underfilled","complete_tier_candidates":10,"diversity":{"distinct_artists":6}},
        }
        self.assertEqual((12,"best_effort_largest_pool"),choose_target(tiers))
        empty={str(t):{"status":"underfilled","complete_tier_candidates":0,"diversity":{"distinct_artists":0}} for t in (12,24,48,96)}
        self.assertEqual((None,"no_candidates"),choose_target(empty))
        overflow={str(t):{"status":"tie_overflow","complete_tier_candidates":1300,"diversity":{"distinct_artists":24}} for t in (12,24,48,96)}
        self.assertEqual((None,"tie_overflow_all_targets"),choose_target(overflow))

    def test_expanded_recovery_is_scoped_and_preserves_complete_tiers(self):
        tiers={str(t):{"status":"tie_overflow","cap":1024,
            "complete_tier_candidates":2212,"diversity":{"distinct_artists":24}}
            for t in (12,24,48,96)}
        recovered=overflow_recovery_tiers("hard techno",tiers)
        self.assertEqual((12,"artist_floor"),choose_target(recovered))
        self.assertEqual(2212,recovered["12"]["complete_tier_candidates"])
        self.assertEqual(EXPANDED_CAP,recovered["12"]["cap"])
        self.assertEqual("tie_overflow",tiers["12"]["status"])
        self.assertIsNone(overflow_recovery_tiers("unrelated",tiers))
        too_large={k:dict(v,complete_tier_candidates=EXPANDED_CAP+1) for k,v in tiers.items()}
        self.assertEqual((None,"tie_overflow_all_targets"),choose_target(overflow_recovery_tiers("hard techno",too_large)))
        with_baseline=dict(tiers)
        with_baseline["12"]=dict(tiers["12"],status="fits",complete_tier_candidates=1000)
        self.assertIsNone(overflow_recovery_tiers("hard techno",with_baseline))

    def test_missing_target_or_duplicate_capacity_rows_fail_closed(self):
        inventory={"snapshot":"s","categories":[{"route":"jazz fusion","evidence_status":"exact_official",
            "mbid":"x","mb_query_candidate":"jazz fusion","eligible_two_or_more":2}]}
        rows=[{"tag":"jazz fusion","target":t,"cap":1024,"status":"underfilled",
            "eligible_pool":4,"complete_tier_candidates":4,"cutoff_votes":None,
            "strictly_above_cutoff":None,"tied_at_cutoff":None} for t in (12,24,48)]
        with self.assertRaisesRegex(ValueError,"missing target/cap"):
            evaluate(self.db,inventory,{"capacity":rows})
        with self.assertRaisesRegex(ValueError,"duplicate target/cap"):
            evaluate(self.db,inventory,{"capacity":rows+ [rows[0]]})

if __name__=="__main__":
    unittest.main()

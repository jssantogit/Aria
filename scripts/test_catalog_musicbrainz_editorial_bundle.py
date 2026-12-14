import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from uuid import UUID

from catalog_musicbrainz_editorial_bundle import build_bundle
from catalog_musicbrainz_compact_shard import Build

SNAPSHOT="20261210-162346"

class EditorialAdaptiveBundleTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name)
        self.workspace=self.root/"workspace"
        self.workspace.mkdir()
        self.output=self.root/"bundle"
        self.report=self.root/"report.json"
        self.genre=UUID("12345678-1234-4234-8234-123456789abc")
        self.db=sqlite3.connect(self.workspace/"projection.sqlite")
        self.addCleanup(self.db.close)
        self.db.executescript("""
        CREATE TABLE tag(id INTEGER PRIMARY KEY,name TEXT);
        CREATE TABLE recording_identity(id INTEGER PRIMARY KEY,gid TEXT NOT NULL UNIQUE);
        CREATE TABLE artist(id INTEGER PRIMARY KEY,gid TEXT NOT NULL);
        CREATE TABLE artist_credit(id INTEGER PRIMARY KEY,artist_count INTEGER NOT NULL);
        CREATE TABLE artist_credit_name(artist_credit INTEGER,position INTEGER,artist INTEGER,
            PRIMARY KEY(artist_credit,position)) WITHOUT ROWID;
        CREATE TABLE fast_association(tag INTEGER,votes INTEGER,recording INTEGER,artist_credit INTEGER);
        CREATE TABLE workspace_genre(tag TEXT PRIMARY KEY,gid TEXT NOT NULL UNIQUE) WITHOUT ROWID;
        CREATE TABLE workspace_tier(tag TEXT,votes INTEGER,n INTEGER,PRIMARY KEY(tag,votes)) WITHOUT ROWID;
        INSERT INTO tag VALUES(1,'jazz fusion');
        INSERT INTO workspace_genre VALUES('jazz fusion','12345678-1234-4234-8234-123456789abc');
        INSERT INTO workspace_tier VALUES('jazz fusion',1,12);
        """)
        for i in range(1,13):
            recording=UUID(int=0x1000+i)
            artist=UUID(int=0x2000+i)
            self.db.execute("INSERT INTO recording_identity VALUES(?,?)",(i,str(recording)))
            self.db.execute("INSERT INTO artist VALUES(?,?)",(i,str(artist)))
            self.db.execute("INSERT INTO artist_credit VALUES(?,1)",(i,))
            self.db.execute("INSERT INTO artist_credit_name VALUES(?,0,?)",(i,i))
            self.db.execute("INSERT INTO fast_association VALUES(1,1,?,?)",(i,i))
        self.db.commit()
        self.inventory={
            "scope":"aria_editorial_index_planning_only","snapshot":SNAPSHOT,
            "editorial_categories":2,"matched":1,"unmatched":1,"shards_approved":0,
            "categories":[
                {"route":"jazz fusion","mbid":str(self.genre),"mb_query_candidate":"jazz fusion","evidence_status":"exact_official"},
                {"route":"unmatched","mbid":None,"mb_query_candidate":None,"evidence_status":"unmatched_in_snapshot"},
            ],
        }
        tier={"status":"fits","cap":1024,"eligible_pool":12,"complete_tier_candidates":12,
              "cutoff_votes":1,"strictly_above_cutoff":0,"tied_at_cutoff":12,
              "diversity":{"distinct_artists":12},"artist_floor_8_possible":True,
              "release_group_diversity":{"recordings":12,"recordings_with_album_group":12,
                  "album_recording_coverage":1.0,"release_group_memberships":12,
                  "distinct_release_groups":12,"distinct_album_groups":12,
                  "mean_release_groups_per_recording":1.0,"max_release_groups_per_recording":1,
                  "largest_release_group_recordings":1,"largest_release_group_share":1/12,
                  "largest_album_group_recordings":1,"largest_album_group_share":1/12,
                  "primary_type_groups":{"Album":12,"EP":0,"Single":0}}}
        self.diversity={
            "scope":"editorial_artist_and_release_group_diversity_planning_only","snapshot":SNAPSHOT,
            "shards_approved":0,
            "recommendation_summary":{"matched_categories":1,"target_distribution":{"12":1},
                "artist_floor_reached":1,"recommended_at_least_8_release_groups":1,
                "recommended_at_least_8_album_groups":1,"best_effort_without_floor":0,"skipped":0,"candidate_rows":12},
            "categories":[
                {"route":"jazz fusion","matched":True,"evidence_status":"exact_official","recommended_target":12,
                 "recommendation_reason":"artist_floor","recommended_candidate_rows":12,
                 "recommended_distinct_artists":12,"recommended_artist_floor_reached":True,
                 "recommended_release_group_diversity":tier["release_group_diversity"],
                 "tiers":{"12":tier}},
                {"route":"unmatched","matched":False,"evidence_status":"unmatched_in_snapshot","recommended_target":None,
                 "recommendation_reason":"unmatched_no_mbid","tiers":None},
            ],
        }

    def test_writes_per_genre_target_bundle_without_approving_publication(self):
        official={"jazz fusion":("jazz fusion",str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})):
            report=build_bundle(self.workspace,self.inventory,self.diversity,
                                self.output,self.report,SNAPSHOT)
        self.assertEqual(1,report["bundle_entries"])
        self.assertEqual({"12":1},report["target_distribution"])
        self.assertEqual(1,report["artist_floor_reached"])
        self.assertEqual(0,report["shards_approved"])
        self.assertEqual(1,report["release_group_floor_8"])
        self.assertEqual(1,report["album_group_floor_8"])
        self.assertIn("release-group metrics are offline membership evidence only",report["limitations"])
        properties=dict(line.split("=",1) for line in (self.output/"expected.properties").read_text().splitlines())
        self.assertEqual("1",properties["entries"])
        self.assertEqual("12",properties["entry.0.target"])
        self.assertEqual("jazz fusion",properties["entry.0.tag"])
        self.assertTrue((self.output/"manifest.bin").is_file())
        self.assertTrue((self.output/"shard-0.bin").is_file())
        self.assertEqual(report,json.loads(self.report.read_text()))

    def test_utf8_official_tag_survives_bundle_roundtrip_properties(self):
        tag = "tropicália"
        self.db.execute("UPDATE tag SET name=?", (tag,))
        self.db.execute("UPDATE workspace_genre SET tag=?", (tag,))
        self.db.execute("UPDATE workspace_tier SET tag=?", (tag,))
        self.db.commit()
        self.inventory["categories"][0].update(route=tag, mb_query_candidate=tag)
        self.diversity["categories"][0]["route"] = tag
        official={tag:(tag,str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})):
            build_bundle(self.workspace,self.inventory,self.diversity,
                         self.output,self.report,SNAPSHOT)
        properties=dict(line.split("=",1) for line in
                        (self.output/"expected.properties").read_text(encoding="utf-8").splitlines())
        self.assertEqual(tag,properties["entry.0.tag"])

    def test_rejects_expanded_cap_outside_recovery_scope(self):
        self.diversity["categories"][0]["recommended_cap"]=2304
        official={"jazz fusion":("jazz fusion",str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})):
            with self.assertRaisesRegex(ValueError,"unapproved overflow recovery"):
                build_bundle(self.workspace,self.inventory,self.diversity,
                             self.output,self.report,SNAPSHOT)
        self.assertFalse(self.output.exists())

    def test_rejects_bundle_over_android_durable_payload_limit(self):
        payload=b"x"*11
        result=Build("fits",12,1,0,12,12,payload,
                     __import__("hashlib").sha256(payload).hexdigest())
        official={"jazz fusion":("jazz fusion",str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})), \
             patch("catalog_musicbrainz_editorial_bundle.from_materialized",return_value=result), \
             patch("catalog_musicbrainz_editorial_bundle.MAX_TOTAL_PAYLOAD_BYTES",10):
            with self.assertRaisesRegex(ValueError,"durable installation payload limit"):
                build_bundle(self.workspace,self.inventory,self.diversity,
                             self.output,self.report,SNAPSHOT)
        self.assertFalse(self.output.exists())

    def test_rejects_route_identity_or_snapshot_mismatch_before_writing(self):
        wrong=dict(self.inventory)
        wrong["snapshot"]="20261211-000000"
        official={"jazz fusion":("jazz fusion",str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})):
            with self.assertRaisesRegex(ValueError,"snapshot"):
                build_bundle(self.workspace,wrong,self.diversity,self.output,self.report,SNAPSHOT)
        self.assertFalse(self.output.exists())

    def test_rejects_top_level_recommendation_summary_mismatch(self):
        bad=json.loads(json.dumps(self.diversity))
        bad["recommendation_summary"]["target_distribution"]={"24":1}
        official={"jazz fusion":("jazz fusion",str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})):
            with self.assertRaisesRegex(ValueError,"top-level diversity recommendation summary mismatch"):
                build_bundle(self.workspace,self.inventory,bad,self.output,self.report,SNAPSHOT)
        self.assertFalse(self.output.exists())

    def test_rejects_recommended_target_without_a_complete_tier(self):
        bad=json.loads(json.dumps(self.diversity))
        bad["categories"][0]["tiers"]["12"]["complete_tier_candidates"]=11
        bad["categories"][0]["tiers"]["12"]["release_group_diversity"]["recordings"]=11
        bad["categories"][0]["recommended_candidate_rows"]=11
        bad["categories"][0]["recommended_release_group_diversity"]["recordings"]=11
        bad["recommendation_summary"]["candidate_rows"]=11
        official={"jazz fusion":("jazz fusion",str(self.genre))}
        with patch("catalog_musicbrainz_editorial_bundle.read_verified_workspace",
                   return_value=(official,{})):
            with self.assertRaisesRegex(ValueError,"tier differs"):
                build_bundle(self.workspace,self.inventory,bad,self.output,self.report,SNAPSHOT)
        self.assertFalse(self.output.exists())

if __name__=="__main__":
    unittest.main()

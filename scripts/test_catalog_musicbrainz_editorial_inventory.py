import hashlib
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from uuid import UUID

from catalog_musicbrainz_editorial_inventory import (
    POWER_METAL_ID, SCOPE, join_inventory, read_categories, read_label_crosswalk, validate_categories,
    read_verified_workspace,
)

class EditorialInventoryTest(unittest.TestCase):
    def test_current_editorial_tree_and_power_metal(self):
        root = Path(__file__).resolve().parents[1]
        rows = read_categories(root)
        labels = read_label_crosswalk(root)
        self.assertEqual("hip hop", labels["hip-hop"])
        self.assertEqual("r&b", labels["rnb"])
        self.assertEqual("alternative country", labels["alt-country"])
        self.assertEqual("melodic trance", labels["uplifting trance"])
        self.assertEqual({
            "cold wave": "coldwave", "euro disco": "euro-disco",
            "italo disco": "italo-disco", "nu-disco": "nu disco",
            "samba rock": "samba-rock", "synthpop": "synth-pop",
        }, {route: labels[route] for route in (
            "cold wave", "euro disco", "italo disco", "nu-disco", "samba rock", "synthpop")})
        by_route = {r["route"]: r for r in rows}
        self.assertEqual(len(rows), len(by_route))
        self.assertNotIn("hard metal", by_route)
        self.assertEqual("metal", by_route["power metal"]["parent"])
        self.assertEqual("rock", by_route["metal"]["parent"])
        self.assertEqual("death metal", by_route["progressive death metal"]["parent"])
        self.assertGreater(sum(r["primary_shortcut"] for r in rows), 12)

    def test_exact_reviewed_and_unmatched_remain_planning_only(self):
        rows = [
            {"route": "power metal", "title": "Power Metal", "parent": "metal", "primary_shortcut": False},
            {"route": "hip-hop", "title": "Hip-hop", "parent": None, "primary_shortcut": True},
            {"route": "progressive death metal", "title": "Progressive Death Metal",
             "parent": "death metal", "primary_shortcut": False},
        ]
        official = {"power metal": ("power metal", POWER_METAL_ID),
                    "hip hop": ("hip hop", str(UUID(int=2)))}
        report = {"scope": SCOPE, "snapshot": "20261202-002233",
                  "fixed_corpus_control_verified": True,
                  "scenarios": [{"tag": k, "official_name": n, "positive": 20,
                                 "eligible_positive": 16, "eligible_two_or_more": 6}
                                for k, (n, _) in official.items()],
                  "capacity": [{"tag": k, "target": 12, "cap": 1024, "status": "fits"}
                               for k in official]}
        plan = join_inventory(rows, official, report, report["snapshot"], {"hip-hop": "hip hop"})
        self.assertEqual(2, plan["matched"])
        self.assertEqual(1, plan["unmatched"])
        self.assertEqual(0, plan["shards_approved"])
        self.assertEqual(["exact_official", "reviewed_label", "unmatched_in_snapshot"],
                         [r["evidence_status"] for r in plan["categories"]])
        self.assertTrue(all(r["publication_status"] == "review_required" for r in plan["categories"]))
        with self.assertRaises(ValueError):
            join_inventory(rows, official, report, "20261203-002233", {})
        with self.assertRaises(ValueError):
            join_inventory(rows, official, dict(report, fixed_corpus_control_verified=False),
                           report["snapshot"], {})
        with self.assertRaises(ValueError):
            join_inventory(rows, official, dict(report, capacity=[]), report["snapshot"], {})

    def test_reviewed_punctuation_variants_join_to_exact_official_names(self):
        root = Path(__file__).resolve().parents[1]
        all_rows = read_categories(root)
        labels = read_label_crosswalk(root)
        aliases = {
            "cold wave": "coldwave", "euro disco": "euro-disco",
            "italo disco": "italo-disco", "nu-disco": "nu disco",
            "samba rock": "samba-rock", "synthpop": "synth-pop",
        }
        rows = [row for row in all_rows if row["route"] in aliases]
        self.assertEqual(set(aliases), {row["route"] for row in rows})
        official = {label: (label, str(UUID(int=index + 100)))
                    for index, label in enumerate(aliases.values())}
        snapshot = "20261210-162346"
        report = {
            "scope": SCOPE, "snapshot": snapshot, "fixed_corpus_control_verified": True,
            "scenarios": [{"tag": label, "official_name": label, "positive": 20,
                           "eligible_positive": 16, "eligible_two_or_more": 12}
                          for label in aliases.values()],
            "capacity": [{"tag": label, "target": 12, "cap": 1024, "status": "fits"}
                         for label in aliases.values()],
        }
        plan = join_inventory(rows, official, report, snapshot, labels)
        self.assertEqual(6, plan["matched"])
        self.assertEqual(0, plan["unmatched"])
        self.assertEqual(0, plan["shards_approved"])
        self.assertTrue(all(row["evidence_status"] == "reviewed_label"
                            for row in plan["categories"]))
        self.assertEqual(set(aliases.values()),
                         {row["official_name"] for row in plan["categories"]})

    def test_workspace_inventory_matches_snapshot_and_rejects_tampering(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            snapshot = "20261210-162346"
            db = root / "projection.sqlite"
            with sqlite3.connect(db) as con:
                con.execute("CREATE TABLE workspace_genre(tag TEXT PRIMARY KEY,gid TEXT UNIQUE)")
                con.execute("INSERT INTO workspace_genre VALUES (?,?)", ("power metal", POWER_METAL_ID))
            report = {"scope": SCOPE, "snapshot": snapshot,
                      "fixed_corpus_control_verified": True,
                      "scenarios": [{"tag": "power metal", "official_name": "power metal"}]}
            control = {"scope": "complete_fixed_corpus_recording_tag_join_to_core_snapshot",
                       "snapshot": snapshot}
            (root / "capacity.json").write_text(json.dumps(report))
            (root / "control.json").write_text(json.dumps(control))
            receipt = {"version": 1, "snapshot": snapshot, "genres": 1,
                       "scope": "private_scratch_workspace_not_release", "layout": "export_only_v1"}
            for name, key in (("projection.sqlite", "database_sha256"),
                              ("capacity.json", "capacity_sha256"), ("control.json", "control_sha256")):
                receipt[key] = hashlib.sha256((root / name).read_bytes()).hexdigest()
            (root / "receipt.json").write_text(json.dumps(receipt))
            names, observed = read_verified_workspace(root, snapshot)
            self.assertEqual({"power metal": ("power metal", POWER_METAL_ID)}, names)
            self.assertEqual(report, observed)
            with self.assertRaisesRegex(ValueError, "snapshot/scope/layout"):
                read_verified_workspace(root, "20261201-002205")
            (root / "capacity.json").write_text("{}")
            with self.assertRaisesRegex(ValueError, "integrity mismatch"):
                read_verified_workspace(root, snapshot)

    def test_melodic_trance_requires_verified_identity(self):
        row = {"route": "uplifting trance", "title": "Uplifting Trance",
               "parent": "trance", "primary_shortcut": False}
        report = {"scope": SCOPE, "snapshot": "20261210-162346",
                  "fixed_corpus_control_verified": True,
                  "scenarios": [{"tag": "melodic trance", "official_name": "melodic trance",
                                 "positive": 20, "eligible_positive": 16, "eligible_two_or_more": 12}],
                  "capacity": [{"tag": "melodic trance", "target": 12, "cap": 1024, "status": "fits"}]}
        labels = {"uplifting trance": "melodic trance"}
        gid = "13e409d0-fe4a-4dd4-a957-6e06462b085f"
        plan = join_inventory([row], {"melodic trance": ("melodic trance", gid)},
                              report, report["snapshot"], labels)
        self.assertEqual(gid, plan["categories"][0]["mbid"])
        self.assertEqual(0, plan["shards_approved"])
        with self.assertRaisesRegex(ValueError, "Melodic Trance MBID"):
            join_inventory([row], {"melodic trance": ("melodic trance", str(UUID(int=1)))},
                           report, report["snapshot"], labels)

    def test_wrong_power_metal_identity_fails(self):
        rows = [{"route": "power metal", "title": "Power Metal", "parent": "metal",
                 "primary_shortcut": False}]
        official = {"power metal": ("power metal", str(UUID(int=1)))}
        report = {"scope": SCOPE, "snapshot": "20261202-002233",
                  "fixed_corpus_control_verified": True,
                  "scenarios": [{"tag": "power metal", "official_name": "power metal",
                                 "positive": 20, "eligible_positive": 16, "eligible_two_or_more": 6}],
                  "capacity": [{"tag": "power metal", "target": 12, "cap": 1024}]}
        with self.assertRaisesRegex(ValueError, "Power Metal MBID"):
            join_inventory(rows, official, report, report["snapshot"], {"hip-hop": "hip hop"})

if __name__ == "__main__":
    unittest.main()

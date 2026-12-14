import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from catalog_musicbrainz_compact_shard import synthetic_id
from catalog_recording_tag_global_eligibility import TAGS,audit
from catalog_recording_tag_taxonomy_capacity import audit as global_audit
from catalog_musicbrainz_shard_export_audit import prove
from catalog_musicbrainz_fast_workspace import prepare,export,sha,dump
from catalog_musicbrainz_editorial_diversity import release_group_diversity
from test_catalog_recording_tag_global_eligibility import GlobalEligibilityTest,archive

class FastWorkspaceTest(unittest.TestCase):
    def test_reopen_reselect_and_tamper(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            derived,core,tables=GlobalEligibilityTest().fixture(root)
            for row in tables["recording"]:
                row[1]=str(synthetic_id(int(row[0])))
            tables["genre"]=[[str(i),str(synthetic_id(900+i)),tag,"","0",""]
                             for i,tag in enumerate(TAGS,1)]
            archive(core,tables)
            query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql")
            snapshot="20261128-002205"
            control=audit(derived,core,root/"control.sqlite",query.read_text())
            control["snapshot"]=snapshot
            capacity=global_audit(core,derived,root/"capacity.sqlite",query.read_text(),snapshot,control)
            dump(root/"control.json",control)
            dump(root/"capacity.json",capacity)
            sums=root/"SHA256SUMS"
            sums.write_text(sha(core)+"  mbdump.tar.bz2\n"+sha(derived)+"  mbdump-derived.tar.bz2\n")
            args=(core,derived,sums,snapshot,query,root/"control.json",root/"capacity.json",root/"workspace")
            receipt=prepare(*args,benchmark=True)
            self.assertTrue(json.loads((root/"workspace/benchmark.json").read_text())["byte_equivalent"])
            self.assertEqual(12,receipt["genres"])
            self.assertEqual("export_only_v1",receipt["layout"])
            with sqlite3.connect(root/"workspace/projection.sqlite") as db:
                tables={r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
                self.assertEqual({"tag","recording_identity","artist","artist_credit","artist_credit_name","fast_association","workspace_genre","workspace_tier","recording_release_group"},tables)
                self.assertEqual([(1,1,"Album"),(4,1,"Album"),(10,1,"Album")],
                    db.execute("SELECT recording,release_group,primary_type FROM recording_release_group ORDER BY recording,release_group").fetchall())
                for tag in TAGS:
                    expected=db.execute("""SELECT COUNT(*) FROM fast_association f JOIN tag t ON t.id=f.tag WHERE t.name=?""",(tag,)).fetchone()[0]
                    self.assertEqual(expected,release_group_diversity(db,tag,1,expected)["recordings"])
                self.assertGreater(receipt["full_projection_bytes"],(root/"workspace/projection.sqlite").stat().st_size)
            self.assertEqual("external_exact_match",receipt["capacity_evidence"])
            integrated=prepare(*args[:5],None,None,root/"integrated")
            self.assertEqual("same_snapshot_independent_fixed_query",integrated["control_evidence"])
            self.assertIsNone(integrated["external_control_sha256"])
            self.assertEqual(control["histogram"],json.loads((root/"integrated/control.json").read_text())["histogram"])
            self.assertEqual("same_projection_independent_sql_and_fixed_control",integrated["capacity_evidence"])
            self.assertEqual(capacity["scenarios"],json.loads((root/"integrated/capacity.json").read_text())["scenarios"])
            seed=[{"name":tag,"id":str(synthetic_id(900+i))} for i,tag in enumerate(TAGS,1)]
            dump(root/"seed.json",seed)
            seeded=prepare(*args[:5],None,None,root/"seeded",taxonomy_seed=root/"seed.json")
            self.assertEqual("api_seed_exact_snapshot_match",seeded["taxonomy_evidence"])
            self.assertEqual(integrated["database_sha256"],seeded["database_sha256"])
            self.assertEqual(capacity["scenarios"],json.loads((root/"seeded/capacity.json").read_text())["scenarios"])
            for label,modified in (
                ("missing",seed[:-1]),
                ("extra",seed+[{"name":"new style","id":str(synthetic_id(9999))}]),
                ("changed",[dict(seed[0],id=str(synthetic_id(9999)))]+seed[1:]),
            ):
                dump(root/(label+".json"),modified)
                with self.assertRaisesRegex(ValueError,"taxonomy seed differs|fixed controls absent"):
                    prepare(*args[:5],None,None,root/label,taxonomy_seed=root/(label+".json"))
                self.assertFalse((root/label).exists())
            old={}
            prove(core,derived,root/"old.sqlite",query.read_text(),snapshot,control,
                  on_encoded=lambda genre,tag,result:old.update({tag:result}))
            first=export(root/"workspace",snapshot,["jazz fusion"],root/"one")
            self.assertEqual(old["jazz fusion"].payload,(root/"one"/first[0]["file"]).read_bytes())
            combined=export(root/"integrated",snapshot,["jazz fusion"],root/"combined")
            self.assertEqual(old["jazz fusion"].payload,(root/"combined"/combined[0]["file"]).read_bytes())
            second=export(root/"workspace",snapshot,list(TAGS),root/"all")
            for row in second:
                if row["file"]:
                    self.assertEqual(old[row["tag"]].payload,(root/"all"/row["file"]).read_bytes())
            self.assertEqual(receipt["database_sha256"],sha(root/"workspace/projection.sqlite"))
            with self.assertRaisesRegex(ValueError,"unknown exact"):
                export(root/"workspace",snapshot,["not official"],root/"unknown")
            self.assertFalse((root/"unknown").exists())
            with self.assertRaisesRegex(ValueError,"snapshot/integrity"):
                export(root/"workspace","20261201-002205",["jazz fusion"],root/"wrong")
            with (root/"workspace/projection.sqlite").open("ab") as f:
                f.write(b"tamper")
            with self.assertRaisesRegex(ValueError,"snapshot/integrity"):
                export(root/"workspace",snapshot,["jazz fusion"],root/"tampered")
            self.assertFalse((root/"tampered").exists())
            sums.write_text("0"*64+"  mbdump.tar.bz2\n"+sha(derived)+"  mbdump-derived.tar.bz2\n")
            with self.assertRaisesRegex(ValueError,"checksum mismatch"):
                prepare(*args[:-1],root/"bad-workspace")
            self.assertFalse((root/"bad-workspace").exists())

if __name__=="__main__":
    unittest.main()

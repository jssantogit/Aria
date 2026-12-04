import io
import tarfile
import tempfile
import unittest
from pathlib import Path
from catalog_recording_tag_global_eligibility import audit, WIDTHS

def archive(path, tables):
    with tarfile.open(path, "w:bz2") as out:
        for name, rows in tables.items():
            data = "".join("\t".join(row) + "\n" for row in rows).encode()
            member = tarfile.TarInfo("mbdump/" + name)
            member.size = len(data)
            out.addfile(member, io.BytesIO(data))

def row(name, values):
    result = [r"\N"] * WIDTHS[name]
    for index, value in values.items():
        result[index] = str(value)
    return result

class GlobalEligibilityTest(unittest.TestCase):
    def fixture(self, root):
        derived = root / "derived.tar.bz2"
        core = root / "core.tar.bz2"
        archive(derived, {"recording_tag": [["1","1","3",""], ["2","1","2",""],
                ["3","1","4",""], ["4","1","1",""], ["5","1","-1",""], ["7","1","5",""], ["8","1","2",""],
                ["9","1","7",""], ["10","1","6",""], ["6","2","99",""]],
            "tag": [["1","jazz fusion",""],["2","jazz fusion rock",""]]})
        tables = {
            "recording": [row("recording",{0:i,3:3 if i==8 else (2 if i in (5,7) else 1),8:"t" if i==3 else "f"}) for i in range(1,11)],
            "track": [row("track",{2:1,3:1,4:1,11:"f"}),row("track",{2:1,3:1,4:2,11:"f"}),
                      row("track",{2:2,3:1,4:1,11:"t"}),row("track",{2:2,3:2,4:1,11:"f"}),
                      row("track",{2:3,3:1,4:1,11:"f"}),row("track",{2:4,3:1,4:1,11:"f"}),
                      row("track",{2:5,3:1,4:1,11:"f"}),row("track",{2:7,3:1,4:1,11:"f"}),row("track",{2:8,3:1,4:1,11:"f"}),
                      row("track",{2:9,3:1,4:0,11:"f"}),row("track",{2:10,3:1,4:0,11:"f"}),
                      row("track",{2:10,3:1,4:1,11:"f"})],
            "artist":[row("artist",{0:10,1:"00000000-0000-4000-8000-000000000010"}),
                      row("artist",{0:11,1:"00000000-0000-4000-8000-000000000011"}),
                      row("artist",{0:12,1:"00000000-0000-4000-8000-000000000012"})],
            "artist_credit":[row("artist_credit",{0:1,2:2}),row("artist_credit",{0:2,2:2})],
            "artist_credit_name":[row("artist_credit_name",{0:1,1:0,2:10}),
                                  row("artist_credit_name",{0:1,1:1,2:11}),
                                  row("artist_credit_name",{0:2,1:0,2:12}),
                                  row("artist_credit_name",{0:2,1:2,2:11})],
            "isrc":[row("isrc",{1:1}),row("isrc",{1:1})],
            "medium":[row("medium",{0:1,1:1}),row("medium",{0:2,1:2})],
            "release":[row("release",{0:1,4:1,5:1}),row("release",{0:2,4:1,5:2})],
            "release_status":[row("release_status",{0:1,1:"Official"}),row("release_status",{0:2,1:"Bootleg"})],
            "release_group":[row("release_group",{0:1,4:1})],
            "release_group_primary_type":[row("release_group_primary_type",{0:1,1:"Album"})],
        }
        archive(core,tables)
        return derived,core,tables

    def test_join_uses_exact_tag_and_same_audio_release(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            derived,core,_ = self.fixture(root)
            query = Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            report = audit(derived,core,root/"audit.sqlite",query)
            jazz = next(x for x in report["scenarios"] if x["tag"]=="jazz fusion")
            self.assertEqual((8,3,2),(jazz["positive"],jazz["eligible_positive"],jazz["eligible_two_or_more"]))
            self.assertIsNone(jazz["cutoff_12"])
            buckets = [b for b in report["histogram"] if b["tag_name"]=="jazz fusion"]
            self.assertEqual(1,sum(b["recordings_with_isrc"] for b in buckets))
            self.assertEqual(9,sum(b["recording_tag_rows"] for b in buckets))
            incomplete = [b for b in buckets if b["net_votes"] == 5]
            self.assertEqual(1,sum(b["recording_tag_rows"] for b in incomplete if b["eligibility"] == "incomplete_artist_credit"))
            self.assertTrue(any(b["eligibility"] == "missing_artist_credit" for b in buckets))
            pregap_only = [b for b in buckets if b["net_votes"] == 7]
            self.assertEqual(1,sum(b["recording_tag_rows"] for b in pregap_only if b["eligibility"] == "no_eligible_release"))
            pregap_and_audio = [b for b in buckets if b["net_votes"] == 6]
            self.assertEqual(1,sum(b["recording_tag_rows"] for b in pregap_and_audio if b["eligibility"] == "eligible_official_nonvideo"))

    def test_negative_track_position_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            derived,core,tables = self.fixture(root)
            tables["track"].append(row("track",{2:1,3:1,4:-1,11:"f"}))
            archive(core,tables)
            query = Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            with self.assertRaisesRegex(ValueError,"negative track position"):
                audit(derived,core,root/"audit.sqlite",query)

    def test_missing_required_table_is_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            derived,core,tables = self.fixture(root)
            del tables["track"]
            archive(core,tables)
            with self.assertRaisesRegex(ValueError,"missing archive tables: track"):
                audit(derived,core,root/"audit.sqlite","SELECT 1")

if __name__ == "__main__":
    unittest.main()

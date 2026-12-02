import io
import tarfile
import tempfile
import unittest
from pathlib import Path
from collections import Counter
from catalog_recording_tag_density import audit, metrics

class DensityTest(unittest.TestCase):
    def fixture(self, tags, recs, extra=()):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        p = Path(d.name) / "fixture.tar.bz2"
        with tarfile.open(p, "w:bz2") as a:
            for name, data in [("recording_tag", recs), ("tag", tags), *extra]:
                raw = data.encode()
                m = tarfile.TarInfo("mbdump/" + name)
                m.size = len(raw)
                a.addfile(m, io.BytesIO(raw))
        return p
    def test_full_table_not_search_order(self):
        p = self.fixture("1\tjazz fusion\t9\n2\tjazz fusion rock\t1\n",
                         "1\t1\t1\ttime\n2\t1\t3\ttime\n3\t1\t-1\ttime\n4\t2\t99\ttime\n5\t1\t0\ttime\n")
        a, b = audit(p, ("jazz fusion", "dark ambient"), 2)["scenarios"]
        self.assertEqual(a["positive_recordings"], 2)
        self.assertEqual(a["nonpositive_recordings"], 2)
        self.assertEqual(a["max_positive_net_votes"], 3)
        self.assertEqual(a["top_k_cutoff_net_votes"], 1)
        self.assertFalse(a["cutoff_needs_tiebreaker"])
        self.assertEqual(b["status"], "tag_absent")
    def test_rank_tie(self):
        a = metrics(Counter({5:2, 3:20, 1:100}), 12)
        self.assertEqual((a["top_k_cutoff_net_votes"], a["strictly_above_cutoff"], a["tied_at_cutoff"]), (3,2,20))
        self.assertTrue(a["cutoff_needs_tiebreaker"])
    def test_no_positive(self):
        self.assertIsNone(metrics(Counter({0:10}), 12)["top_k_cutoff_net_votes"])
    def test_duplicate_association(self):
        with self.assertRaisesRegex(ValueError, "duplicate recording/tag"):
            audit(self.fixture("1\tjazz fusion\t1\n", "1\t1\t1\ttime\n1\t1\t2\ttime\n"))
    def test_duplicate_table(self):
        with self.assertRaisesRegex(ValueError, "duplicate or invalid table"):
            audit(self.fixture("1\tjazz fusion\t1\n", "", [("tag","1\tjazz fusion\t1\n")]))
    def test_schema_change(self):
        with self.assertRaisesRegex(ValueError, "unexpected recording_tag schema"):
            audit(self.fixture("1\tjazz fusion\t1\n", "1\t1\t1\n"))
    def test_ambiguous_tag(self):
        with self.assertRaisesRegex(ValueError, "ambiguous tag"):
            audit(self.fixture("1\tjazz fusion\t1\n2\tjazz fusion\t1\n", ""))
if __name__ == "__main__":
    unittest.main()

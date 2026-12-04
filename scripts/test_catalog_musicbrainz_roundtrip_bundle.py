import unittest
from types import SimpleNamespace
from uuid import UUID

from catalog_musicbrainz_roundtrip_bundle import validate_real_results, validate_approved_aggregate


class RealRoundtripBundleValidationTest(unittest.TestCase):
    def setUp(self):
        self.tags = [f"canonical-tag-{i}" for i in range(12)]
        self.results = [
            (UUID(int=i + 1), tag, 12, SimpleNamespace(status="fits"))
            for i, tag in enumerate(self.tags)
        ]

    def test_requires_all_twelve_unique_tags_and_genres(self):
        self.assertEqual(12, validate_real_results(self.results, self.tags))

    def test_rejects_missing_or_duplicate_tag(self):
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(self.results[:-1], self.tags)
        duplicate = self.results.copy()
        duplicate[-1] = (duplicate[-1][0], duplicate[0][1], 12, duplicate[-1][3])
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(duplicate, self.tags)

    def test_rejects_duplicate_genre_identity(self):
        duplicate = self.results.copy()
        duplicate[-1] = (duplicate[0][0], duplicate[-1][1], 12, duplicate[-1][3])
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(duplicate, self.tags)

    def test_rejects_underfilled_or_tie_overflow_shard(self):
        invalid = self.results.copy()
        invalid[4] = (invalid[4][0], invalid[4][1], 12, SimpleNamespace(status="tie_overflow"))
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(invalid, self.tags)

    def test_uses_four_field_result_records(self):
        malformed = [(genre, tag, result) for genre, tag, _, result in self.results]
        with self.assertRaises(ValueError):
            validate_real_results(malformed, self.tags)


class ApprovedExportAggregateMatchTest(unittest.TestCase):
    def fixture(self, root):
        from pathlib import Path
        import json
        expected = root / "expected.properties"
        report = root / "approved.json"
        lines = ["entries=12", "snapshot=1796170953"]
        scenarios = []
        for i in range(12):
            tag = f"canonical-tag-{i}"
            lines.extend([
                f"entry.{i}.tag={tag}", f"entry.{i}.target=12",
                f"entry.{i}.eligible={100+i}", f"entry.{i}.cutoff=5",
                f"entry.{i}.above=2", f"entry.{i}.tied=3",
                f"entry.{i}.rows=5", f"entry.{i}.bytes=256",
            ])
            scenarios.append({
                "tag": tag, "status": "fits", "eligible": 100+i,
                "cutoff": 5, "above": 2, "tied": 3,
                "complete_rows": 5, "encoded_bytes": 256,
            })
        expected.write_text("\n".join(lines)+"\n", encoding="ascii")
        report.write_text(json.dumps({
            "scope": "ephemeral_fixed_corpus_compact_export_aggregate",
            "snapshot": "20261202-002233", "target": 12, "cap": 1024,
            "independent_histogram_verified": True, "real_payloads_retained": False,
            "scenarios": scenarios,
        }), encoding="utf-8")
        return expected, report

    def test_exact_approved_export_aggregate_matches(self):
        from tempfile import TemporaryDirectory
        from pathlib import Path
        with TemporaryDirectory() as directory:
            expected, report = self.fixture(Path(directory))
            self.assertEqual(12, validate_approved_aggregate(expected, report))

    def test_rejects_changed_metrics_snapshot_scope_and_payload_retention(self):
        from tempfile import TemporaryDirectory
        from pathlib import Path
        import json
        for mutate in (
            lambda data: data["scenarios"][0].update(encoded_bytes=257),
            lambda data: data.update(snapshot="20261201-002233"),
            lambda data: data.update(real_payloads_retained=True),
            lambda data: data.update(independent_histogram_verified=False),
            lambda data: data["scenarios"].pop(),
        ):
            with TemporaryDirectory() as directory:
                expected, report = self.fixture(Path(directory))
                data = json.loads(report.read_text(encoding="utf-8"))
                mutate(data)
                report.write_text(json.dumps(data), encoding="utf-8")
                with self.assertRaises(ValueError):
                    validate_approved_aggregate(expected, report)

    def test_rejects_duplicate_tag_and_wrong_target(self):
        from tempfile import TemporaryDirectory
        from pathlib import Path
        import json
        for field, value in (("tag", "canonical-tag-0"), ("target", 24)):
            with TemporaryDirectory() as directory:
                expected, report = self.fixture(Path(directory))
                lines = expected.read_text(encoding="ascii").splitlines()
                prefix = "entry.11." + field + "="
                lines = [prefix + str(value) if line.startswith(prefix) else line for line in lines]
                expected.write_text("\n".join(lines)+"\n", encoding="ascii")
                with self.assertRaises(ValueError):
                    validate_approved_aggregate(expected, report)


if __name__ == "__main__":
    unittest.main()

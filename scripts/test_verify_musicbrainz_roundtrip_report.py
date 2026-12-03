import tempfile
import unittest
from pathlib import Path

from verify_musicbrainz_roundtrip_report import validate


def fixture(root, *, live=None):
    expected = root / "expected.properties"
    expected.write_text(
        "entries=12\n" + "".join(f"entry.{i}.rows=1\n" for i in range(12)),
        encoding="ascii",
    )
    lines = [
        "MB_ROUNDTRIP_READER entries=12 rows=12",
        "MB_BUNDLE_CORRUPTION_GUARD rejected_index=1 floor_unchanged=true",
    ]
    if live is not None:
        lines.append(live)
    xml = root / "result.xml"
    xml.write_text(
        '<testsuite tests="2" skipped="0" failures="0" errors="0">'
        '<testcase name="everySignedBundleEntryMatchesProducerAggregate">'
        '<system-out>' + "\n".join(lines[:1] + (lines[2:] if len(lines) > 2 else [])) +
        '</system-out></testcase>'
        '<testcase name="corruptBundleDoesNotAdvanceTheDurableFloor">'
        '<system-out>' + lines[1] + '</system-out></testcase>'
        '</testsuite>',
        encoding="utf-8",
    )
    return expected, xml


class RoundtripReportTest(unittest.TestCase):
    def test_synthetic_roundtrip_without_live_claim(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            count, rows, live = validate(expected, result, 12)
            self.assertEqual((12, 12, None), (count, rows, live))

    def test_live_proof_requires_one_accepted_recording_per_genre(self):
        with tempfile.TemporaryDirectory() as directory:
            live = ("MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 "
                    "unavailable=7 rejected=12 changed_votes=3 identity_mismatch=2")
            expected, result = fixture(Path(directory), live=live)
            count, rows, stats = validate(expected, result, 12, require_live=True)
            self.assertEqual((12, 12, 31, 12), (count, rows, stats["attempts"], stats["accepted"]))

    def test_live_proof_is_mandatory_when_requested(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            with self.assertRaisesRegex(ValueError, "missing or duplicated"):
                validate(expected, result, 12, require_live=True)

    def test_rejects_incomplete_accounting_and_over_budget(self):
        bad_lines = [
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 unavailable=6 rejected=12 changed_votes=3 identity_mismatch=2",
            "MB_REAL_INDEX_LIVE genres=12 attempts=289 accepted=12 unavailable=277 rejected=0 changed_votes=3 identity_mismatch=0",
            "MB_REAL_INDEX_LIVE genres=11 attempts=31 accepted=12 unavailable=7 rejected=12 changed_votes=3 identity_mismatch=0",
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=11 unavailable=8 rejected=12 changed_votes=3 identity_mismatch=0",
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 unavailable=7 rejected=12 changed_votes=3 identity_mismatch=13",
        ]
        for line in bad_lines:
            with self.subTest(line=line), tempfile.TemporaryDirectory() as directory:
                expected, result = fixture(Path(directory), live=line)
                with self.assertRaises(ValueError):
                    validate(expected, result, 12, require_live=True)


if __name__ == "__main__":
    unittest.main()

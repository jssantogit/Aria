import tempfile
import unittest
from pathlib import Path

from verify_musicbrainz_roundtrip_report import validate


INTEGRITY = "MB_ROUNDTRIP_INTEGRITY entries=12 shards=12 signature_verified=true digests_verified=true"
AUTHORIZATION = "MB_ROUNDTRIP_AUTHORIZATION bundle_preflight_denied=1 provider_preflight_denied=1 checks=73 denied=0"


LIVE = ("MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 "
        "unavailable=7 rejected=12 changed_votes=3 identity_rejected=2 evidence_rejected=4")


def stage(index):
    first = index == 0
    return (
        f"MB_ROUNDTRIP_STAGE index={index} "
        f"status={'TARGET_REACHED_WITH_GAPS' if first else 'TARGET_REACHED'} "
        f"attempts={20 if first else 1} accepted=1 unavailable={7 if first else 0} "
        f"rejected={12 if first else 0} proof_age_seconds=60 candidate_age_seconds=15 "
        f"identity_rejected={2 if first else 0} evidence_rejected={4 if first else 0} "
        f"tag_rejected={1 if first else 0} video_rejected={1 if first else 0} "
        f"release_rejected={2 if first else 0}"
    )


def projection(index, expected=1, actual=1, identity_matches="true"):
    return (
        f"MB_ROUNDTRIP_PROJECTION index={index} expected={expected} "
        f"actual={actual} identity_matches={identity_matches}"
    )


def diversity_stage(index):
    return (f"MB_ROUNDTRIP_DIVERSITY_STAGE index={index} status=TARGET_REACHED attempts=8 "
            "accepted=8 unavailable=0 rejected=0 distinct_artists=8 "
            "release_group_proofs=8 distinct_release_groups=8 distinct_album_groups=6 "
            "floor_reached=true oldest_candidate_age_seconds=12 identity_rejected=0 evidence_rejected=0 "
            "tag_rejected=0 video_rejected=0 release_rejected=0")


def diversity_projection(index):
    return f"MB_ROUNDTRIP_DIVERSITY_PROJECTION index={index} expected=8 actual=8 identity_matches=true"


def fixture(root, *, live=None, stages=None, projections=None, entry_count=12, live_count=12, diversity_count=0):
    expected = root / "expected.properties"
    expected.write_text(
        f"entries={entry_count}\n" + "".join(f"entry.{i}.rows=1\n" for i in range(entry_count)),
        encoding="ascii",
    )
    lines = [
        f"MB_ROUNDTRIP_READER entries={entry_count} rows={entry_count}",
        f"MB_ROUNDTRIP_INTEGRITY entries={entry_count} shards={entry_count} signature_verified=true digests_verified=true",
        f"MB_ROUNDTRIP_DURABLE entries={entry_count} persisted=true reauthenticated=true",
        AUTHORIZATION,
    ]
    if stages is None:
        stages = [stage(i) for i in range(live_count)] if live is not None else []
    if projections is None:
        projections = [projection(i) for i in range(live_count)] if live is not None else []
    lines.extend(stages)
    lines.extend(projections)
    if live is not None:
        lines.append(live)
    if diversity_count:
        lines.append(f"MB_REAL_INDEX_DIVERSITY genres={diversity_count} attempts={diversity_count*8} "
                     f"accepted={diversity_count*8} unavailable=0 rejected=0 floor_reached={diversity_count} "
                     f"release_group_proofs={diversity_count*8} distinct_release_groups={diversity_count*8} "
                     f"distinct_album_groups={diversity_count*6}")
        lines.extend(diversity_stage(i) for i in range(diversity_count))
        lines.extend(diversity_projection(i) for i in range(diversity_count))
    xml = root / "result.xml"
    xml.write_text(
        '<testsuite tests="2" skipped="0" failures="0" errors="0">'
        '<testcase name="everySignedBundleEntryMatchesProducerAggregate">'
        '<system-out>' + "\n".join(lines) + '</system-out></testcase>'
        '<testcase name="corruptBundleDoesNotAdvanceTheDurableFloor">'
        '<system-out>MB_BUNDLE_CORRUPTION_GUARD rejected_index=1 floor_unchanged=true</system-out>'
        '</testcase></testsuite>',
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
                    "unavailable=7 rejected=12 changed_votes=3 identity_rejected=2 evidence_rejected=4")
            expected, result = fixture(Path(directory), live=live)
            count, rows, stats = validate(expected, result, 12, require_live=True)
            self.assertEqual((12, 12, 31, 12), (count, rows, stats["attempts"], stats["accepted"]))
            self.assertEqual((2, 4), (stats["identity_rejected"], stats["evidence_rejected"]))
            self.assertEqual(6, stats["unclassified_rejected"])
            self.assertEqual(12, stats["projections_verified"])

    def test_live_sample_can_validate_a_large_signed_bundle(self):
        with tempfile.TemporaryDirectory() as directory:
            live = ("MB_REAL_INDEX_LIVE genres=3 attempts=22 accepted=3 "
                    "unavailable=7 rejected=12 changed_votes=1 identity_rejected=2 evidence_rejected=4")
            expected, result = fixture(Path(directory), live=live, entry_count=316, live_count=3, diversity_count=2)
            count, rows, stats = validate(expected, result, 316, require_live=True, required_live=3, required_diversity=2)
            self.assertEqual((316,316,22,3,3),(count,rows,stats["attempts"],stats["accepted"],stats["projections_verified"]))
            self.assertEqual((2,16,16,2),(stats["diversity"]["genres"],stats["diversity"]["attempts"],
                stats["diversity"]["accepted"],stats["diversity"]["floor_reached"]))
            self.assertEqual((16,16,12),(stats["diversity"]["release_group_proofs"],
                stats["diversity"]["distinct_release_groups"],stats["diversity"]["distinct_album_groups"]))

    def test_diversity_proof_fails_when_artist_floor_is_not_reached(self):
        with tempfile.TemporaryDirectory() as directory:
            live = ("MB_REAL_INDEX_LIVE genres=1 attempts=20 accepted=1 "
                    "unavailable=7 rejected=12 changed_votes=0 identity_rejected=2 evidence_rejected=4")
            expected, result = fixture(Path(directory), live=live, live_count=1, diversity_count=1)
            result.write_text(result.read_text(encoding="utf-8").replace(
                "distinct_artists=8 release_group_proofs=8",
                "distinct_artists=7 release_group_proofs=8").replace(
                "floor_reached=true oldest_candidate_age_seconds=12",
                "floor_reached=false oldest_candidate_age_seconds=12"),
                encoding="utf-8")
            with self.assertRaisesRegex(ValueError,"live diversity floor"):
                validate(expected,result,12,require_live=True,required_live=1,required_diversity=1)

    def test_diversity_proof_requires_exact_release_group_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            live = ("MB_REAL_INDEX_LIVE genres=1 attempts=20 accepted=1 "
                    "unavailable=7 rejected=12 changed_votes=0 identity_rejected=2 evidence_rejected=4")
            expected, result = fixture(Path(directory), live=live, live_count=1, diversity_count=1)
            result.write_text(result.read_text(encoding="utf-8").replace(
                "distinct_artists=8 release_group_proofs=8","distinct_artists=8 release_group_proofs=7"),encoding="utf-8")
            with self.assertRaisesRegex(ValueError,"release-group"):
                validate(expected,result,12,require_live=True,required_live=1,required_diversity=1)

    def test_live_stage_breakdown_is_reported(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory), live=LIVE)
            _, _, stats = validate(expected, result, 12, require_live=True)
            self.assertEqual((1, 1, 2), tuple(stats[k] for k in
                ("tag_rejected", "video_rejected", "release_rejected")))

    def test_live_stage_can_finish_after_five_minutes_if_candidate_is_fresh(self):
        with tempfile.TemporaryDirectory() as directory:
            stages = [stage(i).replace("proof_age_seconds=60", "proof_age_seconds=900")
                      for i in range(12)]
            expected, result = fixture(Path(directory), live=LIVE, stages=stages)
            _, _, stats = validate(expected, result, 12, require_live=True)
            self.assertEqual(1, stats["tag_rejected"])

    def test_live_projection_requires_one_matching_identity_per_shard(self):
        good = [projection(i) for i in range(12)]
        variants = [
            good[:-1],
            good + [good[-1]],
            [good[1], good[0], *good[2:]],
            [good[0].replace("expected=1", "expected=2"), *good[1:]],
            [good[0].replace("actual=1", "actual=0"), *good[1:]],
            [good[0].replace("identity_matches=true", "identity_matches=false"), *good[1:]],
            [good[0].replace("index=0", "index=1"), *good[1:]],
        ]
        for projections in variants:
            with self.subTest(projections=projections), tempfile.TemporaryDirectory() as directory:
                expected, result = fixture(Path(directory), live=LIVE, projections=projections)
                with self.assertRaises(ValueError):
                    validate(expected, result, 12, require_live=True)

    def test_live_stages_reject_missing_duplicate_stale_or_inconsistent_proof(self):
        good = [stage(i) for i in range(12)]
        variants = [
            good[:-1],
            good + [good[-1]],
            [good[1], good[0], *good[2:]],
            [good[0].replace("candidate_age_seconds=15", "candidate_age_seconds=301"), *good[1:]],
            [good[0].replace("candidate_age_seconds=15", "candidate_age_seconds=-1"), *good[1:]],
            [good[0].replace("candidate_age_seconds=15", "candidate_age_seconds=61"), *good[1:]],
            [good[0].replace("release_rejected=2", "release_rejected=3"), *good[1:]],
            [good[0].replace("identity_rejected=2", "identity_rejected=3"), *good[1:]],
            [good[0].replace("status=TARGET_REACHED_WITH_GAPS", "status=TARGET_REACHED"), *good[1:]],
            [good[0].replace("attempts=20", "attempts=21"), *good[1:]],
            [good[0].replace("accepted=1", "accepted=0"), *good[1:]],
        ]
        for stages in variants:
            with self.subTest(stages=stages), tempfile.TemporaryDirectory() as directory:
                expected, result = fixture(Path(directory), live=LIVE, stages=stages)
                with self.assertRaises(ValueError):
                    validate(expected, result, 12, require_live=True)

    def test_synthetic_report_cannot_claim_live_stage(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory), stages=[stage(0)])
            with self.assertRaisesRegex(ValueError, "unexpected live proof"):
                validate(expected, result, 12)

    def test_synthetic_report_cannot_claim_live_projection(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory), projections=[projection(0)])
            with self.assertRaisesRegex(ValueError, "unexpected live proof"):
                validate(expected, result, 12)

    def test_live_proof_is_mandatory_when_requested(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            with self.assertRaisesRegex(ValueError, "missing or duplicated"):
                validate(expected, result, 12, require_live=True)

    def test_packed_proof_required_only_for_packed_candidate(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            with self.assertRaisesRegex(ValueError, "packed transport"):
                validate(expected, result, 12, require_packed=True)
            original = result.read_text(encoding="utf-8")
            result.write_text(original.replace(INTEGRITY, INTEGRITY +
                "\nMB_ROUNDTRIP_PACKED entries=12 payload_matches=true"), encoding="utf-8")
            self.assertEqual((12,12,None), validate(expected,result,12,require_packed=True))
            with self.assertRaisesRegex(ValueError, "unexpected packed"):
                validate(expected,result,12)
            result.write_text(result.read_text(encoding="utf-8").replace(
                "payload_matches=true","payload_matches=false"), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "packed transport"):
                validate(expected,result,12,require_packed=True)

    def test_report_requires_durable_persistence_proof(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            result.write_text(result.read_text().replace(
                "MB_ROUNDTRIP_DURABLE entries=12 persisted=true reauthenticated=true", ""),
                encoding="utf-8")
            with self.assertRaisesRegex(ValueError,"durable bundle persistence"):
                validate(expected,result,12)

    def test_report_requires_separate_integrity_identity_and_authorization(self):
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            result.write_text(result.read_text().replace(INTEGRITY, ""), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "integrity proof missing"):
                validate(expected, result, 12)
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            result.write_text(result.read_text().replace(AUTHORIZATION, ""), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "authorization proof missing"):
                validate(expected, result, 12)
        with tempfile.TemporaryDirectory() as directory:
            expected, result = fixture(Path(directory))
            result.write_text(result.read_text().replace(AUTHORIZATION,
                "MB_ROUNDTRIP_AUTHORIZATION bundle_preflight_denied=1 provider_preflight_denied=0 checks=73 denied=0"), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "authorization denial"):
                validate(expected, result, 12)

    def test_rejects_incomplete_accounting_and_over_budget(self):
        bad_lines = [
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 unavailable=6 rejected=12 changed_votes=3 identity_rejected=2 evidence_rejected=4",
            "MB_REAL_INDEX_LIVE genres=12 attempts=289 accepted=12 unavailable=277 rejected=0 changed_votes=3 identity_rejected=0 evidence_rejected=0",
            "MB_REAL_INDEX_LIVE genres=11 attempts=31 accepted=12 unavailable=7 rejected=12 changed_votes=3 identity_rejected=0 evidence_rejected=0",
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=11 unavailable=8 rejected=12 changed_votes=3 identity_rejected=0 evidence_rejected=0",
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 unavailable=7 rejected=12 changed_votes=3 identity_rejected=13 evidence_rejected=0",
            "MB_REAL_INDEX_LIVE genres=12 attempts=31 accepted=12 unavailable=7 rejected=12 changed_votes=3 identity_rejected=10 evidence_rejected=10",
        ]
        for line in bad_lines:
            with self.subTest(line=line), tempfile.TemporaryDirectory() as directory:
                expected, result = fixture(Path(directory), live=line)
                with self.assertRaises(ValueError):
                    validate(expected, result, 12, require_live=True)


if __name__ == "__main__":
    unittest.main()

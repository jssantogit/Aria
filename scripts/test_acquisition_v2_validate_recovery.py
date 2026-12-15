import unittest
from acquisition_v2_validate_recovery import validate

CASE = "seventeen_very_nice"


def sample():
    report = dict(case=CASE, initial_status="RECOVER_EVIDENCE",
                  final_status="PROVISIONAL", reason="NONE", planned="1",
                  inspected="1", corroborated="1", contradictory="0",
                  selected_ordinal="1", cohort_reason="NOT_EVALUATED",
                  cohort_ordinal="0")
    row = dict(case=CASE, ordinal="1", initial_identity="NEEDS_EVIDENCE",
               initial_quality="ELIGIBLE", initial_conflicts="NONE",
               initial_unknown="RELEASE_CONTEXT", final_identity="ELIGIBLE",
               final_quality="ELIGIBLE", final_conflicts="NONE", final_unknown="NONE")
    return report, row


class RecoveryReportTest(unittest.TestCase):
    def test_context_only(self):
        report, row = sample()
        self.assertEqual(validate([CASE], 1, [report], [row])["context_changes"], 1)

    def test_unrelated_evidence_never_changes(self):
        for field, value in (("initial_unknown", "ARTIST"), ("initial_unknown", "VERSION"),
                             ("initial_quality", "NEEDS_EVIDENCE"),
                             ("initial_conflicts", "TITLE")):
            with self.subTest(field=field, value=value):
                report, row = sample()
                row[field] = value
                with self.assertRaises(AssertionError):
                    validate([CASE], 1, [report], [row])

    def test_reason_sets_cannot_fabricate_eligibility(self):
        for changes in (
            {"initial_identity": "ELIGIBLE"},
            {"initial_quality": "REJECTED"},
            {"initial_unknown": "RELEASE_CONTEXT,RELEASE_CONTEXT"},
            {"initial_unknown": "AMBIGUOUS_CLAIMS"},
            {"initial_conflicts": "RELEASE_CONTEXT"},
            {"final_identity": "NEEDS_EVIDENCE"},
            {"final_quality": "NEEDS_EVIDENCE"},
        ):
            with self.subTest(changes=changes):
                report, row = sample()
                row.update(changes)
                with self.assertRaises(AssertionError):
                    validate([CASE], 1, [report], [row])

    def test_fake_counts_and_winner_rejected(self):
        for field, value in (("corroborated", "2"), ("selected_ordinal", "2"),
                             ("reason", "VERSION"), ("cohort_ordinal", "1")):
            with self.subTest(field=field):
                report, row = sample()
                report[field] = value
                with self.assertRaises(AssertionError):
                    validate([CASE], 1, [report], [row])

    def test_blocked_round_may_discard_final_assessments(self):
        report, row = sample()
        report.update(final_status="ABSTAIN", reason="INCOMPLETE_SAMPLE",
                      selected_ordinal="0", corroborated="0")
        row.update(final_identity="NOT_EVALUATED", final_quality="NOT_EVALUATED",
                   final_unknown="NONE")
        validate([CASE], 1, [report], [row])

    def test_separate_cohort(self):
        report, row = sample()
        report.update(initial_status="ABSTAIN", final_status="ABSTAIN",
                      reason="AMBIGUOUS_CLAIMS", planned="0", inspected="0",
                      corroborated="0", selected_ordinal="0",
                      cohort_reason="COMPATIBLE_DECLARATIONS", cohort_ordinal="1")
        row.update(initial_identity="ELIGIBLE", initial_unknown="NONE")
        second = dict(row, ordinal="2")
        validate([CASE], 2, [report], [row, second])
        with self.assertRaises(AssertionError):
            validate([CASE], 1, [report], [row])
        report["contradictory"] = "1"
        with self.assertRaises(AssertionError):
            validate([CASE], 2, [report], [row, second])
        report["contradictory"] = "0"
        row["final_unknown"] = "QUALITY"
        with self.assertRaises(AssertionError):
            validate([CASE], 2, [report], [row, second])

    def test_positive_recovery_requires_complete_noncontradictory_round(self):
        for field, value in (("planned", "2"), ("contradictory", "1"),
                             ("initial_status", "ABSTAIN"), ("initial_status", "PROVISIONAL")):
            with self.subTest(field=field):
                report, row = sample()
                report[field] = value
                with self.assertRaises(AssertionError):
                    validate([CASE], 1, [report], [row])

    def test_unchanged_provisional_decision_is_valid(self):
        report, row = sample()
        report.update(initial_status="PROVISIONAL", planned="0", inspected="0", corroborated="0")
        row.update(initial_identity="ELIGIBLE", initial_unknown="NONE")
        self.assertEqual(0, validate([CASE], 1, [report], [row])["context_changes"])


if __name__ == "__main__":
    unittest.main()

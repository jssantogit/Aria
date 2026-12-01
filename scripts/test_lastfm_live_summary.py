import json
import tempfile
import unittest
from pathlib import Path

from lastfm_live_summary import classify, render_summary


def cases(lastfm_status="success", editorial_status="success", selected=0):
    return [
        {
            "scenario": number,
            "status": lastfm_status,
            "editorial_status": editorial_status,
            "accepted_hints": 2,
            "editorial_verified": 3,
            "selected": selected,
        }
        for number in range(1, 13)
    ]


class LastFmLiveSummaryTest(unittest.TestCase):
    def test_verified_intersection_requires_complete_upstream_and_editorial_evidence(self):
        self.assertEqual(
            "observed_with_verified_intersection",
            classify(cases(selected=1), configured=False),
        )

    def test_zero_intersection_after_complete_observation_is_not_a_failure(self):
        self.assertEqual(
            "observed_without_verified_intersection",
            classify(cases(selected=0), configured=False),
        )

    def test_no_lastfm_responses_is_distinct_from_no_intersection(self):
        self.assertEqual(
            "no_successful_responses",
            classify(cases(lastfm_status="unavailable", editorial_status="not_requested"), configured=False),
        )

    def test_partial_lastfm_responses_cannot_be_called_no_intersection(self):
        rows = cases(selected=0)
        rows[-1]["status"] = "timeout"
        self.assertEqual("partial_responses", classify(rows, configured=False))

    def test_partial_verified_intersection_is_not_full_homologation(self):
        rows = cases(selected=1)
        rows[-1]["status"] = "timeout"
        self.assertEqual("partial_verified_intersection", classify(rows, configured=False))

    def test_editorial_unavailable_is_distinct_from_empty_intersection(self):
        rows = cases(editorial_status="not_requested")
        rows[0]["editorial_status"] = "unavailable"
        self.assertEqual("editorial_unavailable", classify(rows, configured=False))

    def test_partial_editorial_failures_are_not_misreported_as_no_intersection(self):
        rows = cases(editorial_status="not_requested")
        rows[0]["editorial_status"] = "success"
        rows[1]["editorial_status"] = "unavailable"
        self.assertEqual("editorial_incomplete", classify(rows, configured=False))

    def test_missing_configuration_takes_precedence_over_empty_corpus(self):
        self.assertEqual("not_configured", classify([], configured=True))

    def test_missing_or_malformed_scenario_is_incomplete(self):
        self.assertEqual("incomplete", classify(cases()[:-1], configured=False))
        self.assertEqual("incomplete", classify(cases(), configured=False, malformed=1))

    def test_no_editorial_query_is_needed_when_lastfm_has_no_hints(self):
        rows = cases(editorial_status="not_requested")
        self.assertEqual(
            "observed_without_verified_intersection",
            classify(rows, configured=False),
        )

    def test_rendered_report_is_aggregate_only_and_contains_each_case(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for row in cases(selected=1):
                (root / f"scenario_{row['scenario']}.json").write_text(
                    json.dumps(row), encoding="utf-8"
                )
            summary, status = render_summary(root)
            self.assertEqual("observed_with_verified_intersection", status)
            self.assertIn("Cases: 12/12", summary)
            self.assertIn("| 12 | success | success | 2 | 3 | 1 |", summary)
            self.assertNotIn("recordingMbid", summary)
            self.assertNotIn("api_key", summary)


if __name__ == "__main__":
    unittest.main()

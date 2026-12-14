import json
import tempfile
import unittest
from pathlib import Path

from lastfm_live_summary import EXPECTED_TAGS, classify, render_summary


def cases(lastfm_status="success", editorial_status="success", selected=0, hints=2, intersection=None):
    rows = []
    for number in range(1, 13):
        status = lastfm_status
        case_editorial = editorial_status
        case_hints = hints
        if status != "success":
            case_hints = 0
            case_editorial = "not_requested"
        if case_editorial == "not_requested":
            case_hints = 0
            editorial_raw = editorial_verified = intersection = 0
        elif case_editorial == "success":
            editorial_raw = 3
            editorial_verified = 3
            intersection = selected if intersection is None else intersection
        else:
            editorial_raw = editorial_verified = intersection = 0
        rows.append({
            "schema": 1,
            "source_payloads_retained": False,
            "scenario": number,
            "tag": EXPECTED_TAGS[number - 1],
            "status": status,
            "http_status": 200 if status == "success" else None,
            "editorial_status": case_editorial,
            "raw_rows": 2 if status == "success" else 0,
            "rows_with_mbid": case_hints,
            "accepted_hints": case_hints,
            "editorial_raw": editorial_raw,
            "editorial_verified": editorial_verified,
            "mbid_intersection": intersection,
            "selected": selected if status == "success" and case_editorial == "success" else 0,
            "requests": 1 if status != "denied" else 0,
        })
    return rows


def make_timeout(row):
    row.update({
        "status": "timeout",
        "http_status": None,
        "editorial_status": "not_requested",
        "raw_rows": 0,
        "rows_with_mbid": 0,
        "accepted_hints": 0,
        "editorial_raw": 0,
        "editorial_verified": 0,
        "mbid_intersection": 0,
        "selected": 0,
    })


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

    def test_mbid_overlap_without_exact_credit_match_is_not_called_no_intersection(self):
        self.assertEqual(
            "mbid_overlap_unverified",
            classify(cases(selected=0, intersection=1), configured=False),
        )
        rows = cases(selected=0, intersection=1)
        make_timeout(rows[-1])
        self.assertEqual("partial_mbid_overlap", classify(rows, configured=False))

    def test_no_lastfm_responses_is_distinct_from_no_intersection(self):
        self.assertEqual(
            "no_successful_responses",
            classify(cases(lastfm_status="unavailable", editorial_status="not_requested"), configured=False),
        )

    def test_partial_lastfm_responses_cannot_be_called_no_intersection(self):
        rows = cases(selected=0)
        make_timeout(rows[-1])
        self.assertEqual("partial_responses", classify(rows, configured=False))

    def test_partial_verified_intersection_is_not_full_homologation(self):
        rows = cases(selected=1)
        make_timeout(rows[-1])
        self.assertEqual("partial_verified_intersection", classify(rows, configured=False))

    def test_editorial_unavailable_is_distinct_from_empty_intersection(self):
        rows = cases(editorial_status="not_requested")
        rows[0].update({
            "rows_with_mbid": 2,
            "accepted_hints": 2,
            "editorial_status": "unavailable_or_timeout",
        })
        self.assertEqual("editorial_unavailable", classify(rows, configured=False))

    def test_partial_editorial_failures_are_not_misreported_as_no_intersection(self):
        rows = cases(editorial_status="not_requested")
        rows[0].update({
            "rows_with_mbid": 2,
            "accepted_hints": 2,
            "editorial_status": "success",
            "editorial_raw": 3,
            "editorial_verified": 3,
        })
        rows[1].update({
            "rows_with_mbid": 2,
            "accepted_hints": 2,
            "editorial_status": "unavailable_or_timeout",
        })
        self.assertEqual("editorial_incomplete", classify(rows, configured=False))

    def test_missing_configuration_takes_precedence_over_empty_corpus(self):
        self.assertEqual("not_configured", classify([], configured=True))

    def test_missing_or_malformed_scenario_is_incomplete(self):
        self.assertEqual("incomplete", classify(cases()[:-1], configured=False))
        self.assertEqual("incomplete", classify(cases(), configured=False, malformed=1))

    def test_no_editorial_query_is_needed_when_lastfm_has_no_hints(self):
        rows = cases(editorial_status="not_requested", hints=0)
        self.assertEqual(
            "observed_without_verified_intersection",
            classify(rows, configured=False),
        )

    def test_inconsistent_metric_relationships_are_incomplete(self):
        rows = cases(selected=1)
        rows[0]["selected"] = 2
        self.assertEqual("incomplete", classify(rows, configured=False))
        rows = cases()
        rows[0]["editorial_raw"] = 0
        self.assertEqual("incomplete", classify(rows, configured=False))

    def test_duplicate_genre_labels_cannot_pass_the_fixed_matrix(self):
        rows = cases()
        rows[-1]["tag"] = rows[0]["tag"]
        self.assertEqual("incomplete", classify(rows, configured=False))

    def test_swapped_fixed_genre_labels_are_incomplete(self):
        rows = cases()
        rows[0]["tag"], rows[1]["tag"] = rows[1]["tag"], rows[0]["tag"]
        self.assertEqual("incomplete", classify(rows, configured=False))

    def test_configuration_marker_cannot_mask_existing_or_malformed_observations(self):
        self.assertEqual("incomplete", classify(cases(), configured=True))
        self.assertEqual("incomplete", classify([], configured=True, malformed=1))

    def test_success_without_a_network_request_is_not_live_evidence(self):
        rows = cases(selected=1)
        rows[0]["requests"] = 0
        self.assertEqual("incomplete", classify(rows, configured=False))

    def test_live_success_requires_a_real_successful_http_response(self):
        for http in (None, 429, 500, True, "200"):
            rows = cases(selected=1)
            rows[0]["http_status"] = http
            self.assertEqual("incomplete", classify(rows, configured=False))
        rows = cases()
        del rows[0]["http_status"]
        self.assertEqual("incomplete", classify(rows, configured=False))

    def test_http_metrics_cannot_claim_rows_without_a_response(self):
        rows = cases(lastfm_status="unavailable")
        rows[0].update(http_status=503, raw_rows=2)
        self.assertEqual("incomplete", classify(rows, configured=False))
        rows = cases(lastfm_status="denied")
        rows[0]["http_status"] = 200
        self.assertEqual("incomplete", classify(rows, configured=False))
        rows = cases(lastfm_status="rate_limited")
        rows[0].update(requests=0, http_status=None)
        rows[1]["http_status"] = 429
        rows[2]["http_status"] = 200
        self.assertEqual("no_successful_responses", classify(rows, configured=False))

    def test_report_does_not_echo_unrecognized_source_fields(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            row = cases()[0]
            row.update(tag="private-payload", status="private-status",
                       editorial_status="private-editorial")
            (root / "scenario_1.json").write_text(json.dumps(row), encoding="utf-8")
            summary, status = render_summary(root)
            self.assertEqual("incomplete", status)
            self.assertNotIn("private-", summary)
            self.assertIn("| 1 | invalid | invalid | invalid |", summary)

    def test_malformed_metric_file_is_reported_as_incomplete(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "scenario_1.json").write_text("{broken", encoding="utf-8")
            summary, status = render_summary(root)
            self.assertEqual("incomplete", status)
            self.assertIn("Malformed metric files: 1", summary)

    def test_only_exact_configuration_marker_can_report_not_configured(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            marker = root / "configuration.json"
            marker.write_text('{"status":"not_configured","source_payloads_retained":false}', encoding="utf-8")
            self.assertEqual("not_configured", render_summary(root)[1])
            for invalid in (
                b"{}",
                b"\\xff",
                b'{"status":"not_configured","source_payloads_retained":0}',
                b'{"status":"not_configured","source_payloads_retained":false,"status":"not_configured"}',
            ):
                marker.write_bytes(invalid)
                self.assertEqual("incomplete", render_summary(root)[1])

    def test_observation_artifacts_require_matching_filename_schema_and_retention(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "scenario_1.json"
            row = cases()[0]
            for changed in (
                dict(row, scenario=2),
                dict(row, schema=True),
                dict(row, schema=2),
                dict(row, source_payloads_retained=True),
                dict(row, source_payloads_retained=0),
            ):
                path.write_text(json.dumps(changed), encoding="utf-8")
                summary, status = render_summary(root)
                self.assertEqual("incomplete", status)
                self.assertIn("Malformed metric files: 1", summary)

    def test_invalid_utf8_and_duplicate_json_fields_are_malformed(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "scenario_1.json"
            row = json.dumps(cases()[0])
            for invalid in (b"\\xff", (row[:-1] + ', "scenario": 1}').encode("utf-8")):
                path.write_bytes(invalid)
                summary, status = render_summary(root)
                self.assertEqual("incomplete", status)
                self.assertIn("Malformed metric files: 1", summary)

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
            self.assertIn("| 12 | post-punk | success | success | 2 | 3 | 1 | 1 |", summary)
            self.assertNotIn("recordingMbid", summary)
            self.assertNotIn("api_key", summary)


if __name__ == "__main__":
    unittest.main()

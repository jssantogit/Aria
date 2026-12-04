import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from report_personal_android_ci import report, extract, SPARSE_SUITE, POLARITY_SUITE, CALIBRATION_SUITE, ARTIST_ROOM_SUITE, SEMANTIC_CONTRAST_SUITE, V1
from report_personal_android_ci import READ_COST_SUITE
from test_report_personal_sparse_depth import matrix
from test_report_personal_sparse_exposure import exposure
from test_report_personal_polarity import row as polarity_row
from test_report_personal_opportunity import row as opportunity_row
from test_report_personal_opportunity_calibration import row as calibration_row
from report_personal_sparse_noise import CONDITIONS
from report_personal_polarity import POOLS

V1_ROW = ("ARIA_PERSONAL_SPARSE_LIBRARY_V1,1,4096,12,8,4,8,140,3956,48,400,16384,"
          "0.0029296875,0,1,0,0.2,0,0.3868528072345416,0,4,0,0,4,0,0")

CLEAN_CASE_ROWS = [
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,1,opportunity-v1-0001,artist:opportunity-v1-0001,Indie Pop,88,7,8,opportunity-v1-0901,artist:opportunity-v1-0901,House,20,DISPLACED_BY_SLOT_5_INSERTION",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,2,opportunity-v1-0002,artist:opportunity-v1-0002,Alternative Rock,91,2,2,opportunity-v1-0902,artist:opportunity-v1-0902,House,30,UNCHANGED_OR_PROMOTED",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,3,opportunity-v1-0003,artist:opportunity-v1-0003,House,92,3,3,opportunity-v1-0903,artist:opportunity-v1-0903,Jazz Fusion,40,UNCHANGED_OR_PROMOTED",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,4,opportunity-v1-0004,artist:opportunity-v1-0004,Jazz Fusion,95,10,11,opportunity-v1-0904,artist:opportunity-v1-0904,House,30,DISPLACED_BY_SLOT_5_INSERTION",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,5,opportunity-v1-0005,artist:opportunity-v1-0005,Indie Pop,96,1,1,opportunity-v1-0905,artist:opportunity-v1-0905,House,20,UNCHANGED_OR_PROMOTED",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,6,opportunity-v1-0006,artist:opportunity-v1-0006,Alternative Rock,97,4,4,opportunity-v1-0906,artist:opportunity-v1-0906,House,20,UNCHANGED_OR_PROMOTED",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,7,opportunity-v1-0007,artist:opportunity-v1-0007,House,98,40,40,opportunity-v1-0907,artist:opportunity-v1-0907,House,20,UNCHANGED_OR_PROMOTED",
    "ARIA_PERSONAL_CLEAN_CASE_V1,1,8,opportunity-v1-0008,artist:opportunity-v1-0008,Jazz Fusion,99,55,55,opportunity-v1-0908,artist:opportunity-v1-0908,House,20,UNCHANGED_OR_PROMOTED",
]
CLEAN_FIRST_LOSS_ROW = "ARIA_PERSONAL_CLEAN_FIRST_LOSS_V1,1,1,opportunity-v1-0001,88,7,8"
READ_COST_ROWS = [
    "ARIA_PERSONAL_ROOM_READ_COST_V1,SPARSE,128,8,64,640,16",
    "ARIA_PERSONAL_ROOM_READ_COST_V1,COLD,500,0,500,2500,4",
    "ARIA_PERSONAL_ROOM_READ_COST_V1,COLD,2000,0,500,10000,16",
    "ARIA_PERSONAL_ROOM_READ_COST_V1,COLD,10000,0,500,50000,80",
]
ARTIST_ROOM_ROWS = [
    "ARIA_PERSONAL_ARTIST_CONCENTRATION_V1,1,162,128,128,0,128,1,4,2,2,2,3,2,1,1",
    "ARIA_PERSONAL_ARTIST_MIXED_POLARITY_V1,1,322,6,2,2,1,1,3,2,0.6666666666666666",
]
SEMANTIC_CONTRAST_ROWS = [
    "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,1,CLEAN,100,1100,700,400,700,400,0,700,0,0,400",
    "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,1,SPARSE,100,1100,700,400,204,95,801,195,9,505,391",
    "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,1,NOISY,100,1100,700,400,410,511,179,385,25,315,375",
    "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,1,RANDOMIZED_NOISY,100,1100,700,400,352,569,179,287,65,413,335",
    "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1,1,ABSENT,100,1100,700,400,0,0,1100,0,0,700,400",
    "ARIA_PERSONAL_SEMANTIC_OVERLAP_V1,1,BRIDGED_DARKWAVE_RANDOMIZED_NOISY,100,1100,300,800,204,717,179,96,108,204,692",
    "ARIA_PERSONAL_SEMANTIC_COPY_V1,1,SHARED_CORRUPTION_STREAM,100,1100,300,800,204,717,179,96,108,204,692",
    "ARIA_PERSONAL_SEMANTIC_COPY_V1,1,INDEPENDENT_CORRUPTION_STREAMS,100,1100,300,800,8,14,1078,4,4,296,796",
]


class AndroidLabReportTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        self.sparse_rows = [V1_ROW] + matrix() + [exposure(condition) for condition in CONDITIONS]
        self.sparse_rows += [opportunity_row(c) if c != "ABSENT" else
                             opportunity_row(c, [0, 0, 0, 0, 0, 0, 800, 800, 0, 0, 0, 8, 0])
                             for c in CONDITIONS]
        self.polarity_rows = [polarity_row(label) for label in POOLS]
        self.calibration_rows = [calibration_row()] + CLEAN_CASE_ROWS + [CLEAN_FIRST_LOSS_ROW]

    def write(self, suite, rows, *, per_case=False, failures="0", classname=None, skipped="0"):
        root = ET.Element("testsuite", name=suite, tests="1", failures=failures, errors="0", skipped=skipped)
        case = ET.SubElement(root, "testcase", name="fixture", classname=classname or suite)
        output = ET.SubElement(case if per_case else root, "system-out")
        output.text = "\n".join(["unrelated private diagnostic", *rows, "unrelated stdout"])
        ET.SubElement(root, "system-err").text = V1_ROW
        path = self.directory / ("TEST-" + suite + ".xml")
        ET.ElementTree(root).write(path, encoding="utf-8")
        return path

    def complete(self):
        self.write(SPARSE_SUITE, self.sparse_rows)
        self.write(POLARITY_SUITE, self.polarity_rows, per_case=True)
        self.write(CALIBRATION_SUITE, self.calibration_rows, per_case=True)
        self.write(ARTIST_ROOM_SUITE, ARTIST_ROOM_ROWS, per_case=True)
        self.write(READ_COST_SUITE, READ_COST_ROWS, per_case=True)
        self.write(SEMANTIC_CONTRAST_SUITE, SEMANTIC_CONTRAST_ROWS, per_case=True)

    def test_complete_report_uses_only_expected_stdout(self):
        self.complete()
        result = report(self.directory)
        self.assertEqual("SYNTHETIC_ANDROID_LAB_EVIDENCE_VALIDATED", result["status"])
        self.assertEqual(4, result["sparse_v1"]["result"]["target_choices"])
        self.assertEqual(4, len(result["sparse_v2"]["exposure"]))
        self.assertEqual(6, result["capped_polarity"]["choices"])
        self.assertEqual(4, len(result["discovery_opportunity"]["conditions"]))
        self.assertEqual(16, result["independent_opportunity_calibration"]["result"]["rated_donors"])
        costs = result["room_read_cost"]
        self.assertEqual("SYNTHETIC_ROOM_SELECT_COUNTS_ONLY", costs["status"])
        self.assertEqual([640, 2500, 10000, 50000], [x["point_selects"] for x in costs["scenarios"]])
        self.assertEqual([16, 4, 16, 80], [x["grouped_selects"] for x in costs["scenarios"]])
        room = result["artist_room"]
        self.assertEqual(128, room["concentration"]["reference"]["selected_donors"])
        self.assertEqual(4, room["concentration"]["artist_balanced"]["selected_donors"])
        self.assertEqual(1.0, room["concentration"]["reference"]["artist_hhi"])
        self.assertEqual(0.375, room["concentration"]["artist_balanced"]["artist_hhi"])
        self.assertEqual(2, room["mixed_polarity"]["directional_support"])
        self.assertTrue(room["mixed_polarity"]["mixed_artist_abstains"])
        contrast = result["semantic_contrast"]
        self.assertEqual("SYNTHETIC_SEMANTIC_CONTRAST_DIAGNOSTIC_ONLY", contrast["status"])
        self.assertEqual(140 / 220, contrast["naive_unrated_unheard_baseline"]["precision"])
        self.assertEqual(1.0, contrast["conditions"]["CLEAN"]["precision"])
        self.assertAlmostEqual(0.9558823529411765, contrast["conditions"]["SPARSE"]["precision"])
        self.assertAlmostEqual(0.27857142857142855, contrast["conditions"]["SPARSE"]["recall"])
        self.assertAlmostEqual(0.9390243902439024, contrast["conditions"]["NOISY"]["precision"])
        self.assertEqual(0.55, contrast["conditions"]["NOISY"]["recall"])
        randomized = contrast["conditions"]["RANDOMIZED_NOISY"]
        self.assertEqual(352, randomized["supported"])
        self.assertEqual(569, randomized["familiar"])
        self.assertEqual(179, randomized["unknown"])
        self.assertAlmostEqual(287 / 352, randomized["precision"])
        self.assertAlmostEqual(287 / 700, randomized["recall"])
        self.assertEqual(65 / 400, randomized["false_positive_rate"])
        self.assertEqual(413 / 700, randomized["false_negative_rate"])
        self.assertIsNone(contrast["conditions"]["ABSENT"]["precision"])
        self.assertEqual(1.0, contrast["conditions"]["ABSENT"]["unknown_rate"])
        overlap = contrast["overlapping_taxonomy"]
        self.assertEqual("BRIDGED_DARKWAVE_RANDOMIZED_NOISY", overlap["condition"])
        self.assertEqual((300, 800), (overlap["clean_oracle_contrastive"], overlap["clean_oracle_familiar"]))
        self.assertEqual((204, 717, 179), (overlap["supported"], overlap["familiar"], overlap["unknown"]))
        self.assertAlmostEqual(96 / 204, overlap["precision"])
        self.assertAlmostEqual(96 / 300, overlap["recall"])
        self.assertAlmostEqual(108 / 800, overlap["false_positive_rate"])
        self.assertAlmostEqual(179 / 1100, overlap["unknown_rate"])
        copy_stress = contrast["copy_agreement_stress"]
        shared = copy_stress["SHARED_CORRUPTION_STREAM"]
        self.assertEqual((204, 717, 179), (shared["supported"], shared["familiar"], shared["unknown"]))
        self.assertAlmostEqual(96 / 204, shared["precision"])
        self.assertAlmostEqual(96 / 300, shared["recall"])
        self.assertAlmostEqual(108 / 800, shared["false_positive_rate"])
        independent = copy_stress["INDEPENDENT_CORRUPTION_STREAMS"]
        self.assertEqual((8, 14, 1078),
                         (independent["supported"], independent["familiar"], independent["unknown"]))
        self.assertAlmostEqual(4 / 8, independent["precision"])
        self.assertAlmostEqual(4 / 300, independent["recall"])
        self.assertAlmostEqual(4 / 800, independent["false_positive_rate"])
        self.assertAlmostEqual(1078 / 1100, independent["unknown_rate"])
        clean = result["independent_opportunity_calibration"]["first_clean_displacement"]
        first = clean["first_displaced_choice"]
        self.assertEqual("opportunity-v1-0001", first["recording_id"])
        self.assertEqual((88, 7, 8), (first["native_rank"], first["personalized_rank"], first["experimental_rank"]))
        self.assertEqual("opportunity-v1-0901", first["promoted_recording_id"])
        self.assertEqual(20, first["promoted_from_rank"])
        self.assertEqual(8, len(clean["choices"]))
        self.assertNotIn("private diagnostic", str(result))

    def test_clean_detail_rejects_unrelated_rank_change(self):
        self.complete()
        mutated = list(self.calibration_rows)
        index = next(i for i, row in enumerate(mutated) if row.startswith(
            "ARIA_PERSONAL_CLEAN_CASE_V1,1,2,"))
        cells = mutated[index].split(",")
        cells[8] = "3"  # Choice 2 should remain at rank 2; no insertion crosses it.
        mutated[index] = ",".join(cells)
        self.write(CALIBRATION_SUITE, mutated, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_clean_first_loss_marker_must_match_earliest_displacement(self):
        self.complete()
        mutated = list(self.calibration_rows)
        index = next(i for i, row in enumerate(mutated) if row.startswith(
            "ARIA_PERSONAL_CLEAN_FIRST_LOSS_V1,"))
        mutated[index] = mutated[index].replace("opportunity-v1-0001", "opportunity-v1-0004")
        self.write(CALIBRATION_SUITE, mutated, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_missing_or_duplicate_metric_cannot_pass(self):
        self.complete()
        for rows in (self.sparse_rows[1:], self.sparse_rows + [V1_ROW]):
            self.write(SPARSE_SUITE, rows)
            with self.assertRaises(ValueError):
                report(self.directory)

    def test_wrong_suite_or_failed_case_cannot_pass(self):
        self.complete()
        for kwargs in ({"failures": "1"}, {"skipped": "1"}, {"classname": "unexpected"}):
            self.write(SPARSE_SUITE, self.sparse_rows, **kwargs)
            with self.assertRaises(ValueError):
                report(self.directory)
        path = self.write(SPARSE_SUITE, self.sparse_rows)
        root = ET.parse(path).getroot()
        ET.SubElement(root.find("testcase"), "failure")
        ET.ElementTree(root).write(path)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_missing_artist_room_suite_cannot_pass(self):
        self.complete()
        (self.directory / ("TEST-" + ARTIST_ROOM_SUITE + ".xml")).unlink()
        with self.assertRaises(FileNotFoundError):
            report(self.directory)

    def test_artist_room_rejects_inconsistent_concentration(self):
        self.complete()
        bad = list(ARTIST_ROOM_ROWS)
        bad[0] = bad[0].replace(",128,128,0,128,1,", ",128,128,0,127,1,")
        self.write(ARTIST_ROOM_SUITE, bad, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_missing_semantic_contrast_suite_cannot_pass(self):
        self.complete()
        (self.directory / ("TEST-" + SEMANTIC_CONTRAST_SUITE + ".xml")).unlink()
        with self.assertRaises(FileNotFoundError):
            report(self.directory)

    def test_semantic_contrast_rejects_inconsistent_counts(self):
        self.complete()
        bad = list(SEMANTIC_CONTRAST_ROWS)
        bad[1] = bad[1].replace(",204,95,801,", ",205,95,800,")
        self.write(SEMANTIC_CONTRAST_SUITE, bad, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)


    def test_missing_overlapping_taxonomy_row_cannot_pass(self):
        self.complete()
        rows = [row for row in SEMANTIC_CONTRAST_ROWS
                if not row.startswith("ARIA_PERSONAL_SEMANTIC_OVERLAP_V1,")]
        self.write(SEMANTIC_CONTRAST_SUITE, rows, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_overlapping_taxonomy_rejects_inconsistent_counts(self):
        self.complete()
        bad = list(SEMANTIC_CONTRAST_ROWS)
        index = next(i for i, row in enumerate(bad)
                     if row.startswith("ARIA_PERSONAL_SEMANTIC_OVERLAP_V1,"))
        bad[index] = bad[index].replace(",204,717,179,96,108,204,692", ",205,717,179,96,108,204,692")
        self.write(SEMANTIC_CONTRAST_SUITE, bad, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_missing_copy_agreement_row_cannot_pass(self):
        self.complete()
        rows = [row for row in SEMANTIC_CONTRAST_ROWS
                if "INDEPENDENT_CORRUPTION_STREAMS" not in row]
        self.write(SEMANTIC_CONTRAST_SUITE, rows, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_copy_agreement_rejects_inconsistent_counts(self):
        self.complete()
        bad = list(SEMANTIC_CONTRAST_ROWS)
        index = next(i for i, row in enumerate(bad)
                     if "INDEPENDENT_CORRUPTION_STREAMS" in row)
        bad[index] = bad[index].replace(",8,14,1078,4,4,296,796", ",9,14,1077,4,4,296,796")
        self.write(SEMANTIC_CONTRAST_SUITE, bad, per_case=True)
        with self.assertRaises(ValueError):
            report(self.directory)

    def test_missing_room_read_cost_suite_cannot_pass(self):
        self.complete()
        (self.directory / ("TEST-" + READ_COST_SUITE + ".xml")).unlink()
        with self.assertRaises(FileNotFoundError):
            report(self.directory)

    def test_room_read_cost_rejects_missing_duplicate_or_inconsistent_scenario(self):
        self.complete()
        for rows in (
            READ_COST_ROWS[:-1],
            READ_COST_ROWS + READ_COST_ROWS[:1],
            [READ_COST_ROWS[0].replace(",640,16", ",640,15"), *READ_COST_ROWS[1:]],
            [READ_COST_ROWS[0].replace(",8,64,", ",9,64,"), *READ_COST_ROWS[1:]],
            [READ_COST_ROWS[0].replace(",640,", ",0640,"), *READ_COST_ROWS[1:]],
        ):
            with self.subTest(rows=rows):
                self.write(READ_COST_SUITE, rows)
                with self.assertRaises(ValueError):
                    report(self.directory)

    def test_missing_calibration_suite_cannot_pass(self):
        self.complete()
        (self.directory / ("TEST-" + CALIBRATION_SUITE + ".xml")).unlink()
        with self.assertRaises(FileNotFoundError):
            report(self.directory)

    def test_missing_suite_cannot_pass(self):
        self.write(SPARSE_SUITE, self.sparse_rows)
        with self.assertRaises(FileNotFoundError):
            report(self.directory)

    def test_rejects_unbounded_or_nonnumeric_payload(self):
        for row in (V1 + "9" * 513, V1 + "private-payload"):
            self.write(SPARSE_SUITE, [row])
            with self.assertRaises(ValueError):
                extract(self.directory, SPARSE_SUITE, (V1,))

    def test_dtd_is_rejected(self):
        path = self.write(SPARSE_SUITE, self.sparse_rows)
        path.write_bytes(b'<!DOCTYPE testsuite [<!ENTITY x "unsafe">]>' + path.read_bytes())
        with self.assertRaises(ValueError):
            extract(self.directory, SPARSE_SUITE, (V1,))


if __name__ == "__main__":
    unittest.main()

import csv
import io
import tempfile
import unittest
import zipfile
from pathlib import Path

from audit_fma_metadata import audit, archive_digests, denylist, member, compatible_license, RAW_FIELDS, CURATED_FIELDS
from plan_acoustic_corpus import FIELDS


def csv_text(rows):
    stream = io.StringIO(newline="")
    csv.writer(stream).writerows(rows)
    stream.seek(0)
    return stream


def fixture():
    cols = sorted(CURATED_FIELDS)
    header = [[""] + [c[0] for c in cols], [""] + [c[1] for c in cols], ["track_id"] + [""] * len(cols)]
    # ID, artist, name, split, title. No identities may appear in the report.
    tracks = [(1, 1, "Artist A", "training", "Alpha"),
              (2, 2, "Artist B", "validation", "Beta"),
              (3, 3, "Sealed Artist", "test", "Sealed Title"),
              (4, 3, "Sealed Artist", "training", "Overlap"),
              (5, 4, "Excluded Artist", "training", "Gamma"),
              (6, 5, "D", "validation", "Delta"),
              (7, 6, "E", "training", "Repeat"),
              (8, 6, "E", "training", "Repeat"),
              (9, 7, "F", "training", "No source"),
              (10, 8, "G", "validation", "No raw"),
              (11, 9, "Excluded Alias", "validation", "Alias"),
              (12, 10, "H", "training", "Unlicensed")]
    raw_cols = sorted(RAW_FIELDS)
    raw_rows = [raw_cols]
    for track, artist, name, split, title in tracks:
        row = {("artist", "id"): str(artist), ("artist", "name"): name, ("set", "split"): split,
               ("track", "title"): title, ("track", "license"): "Attribution", ("track", "genre_top"): "Rock",
               ("track", "duration"): "90"}
        header.append([str(track)] + [row[c] for c in cols])
        if track == 10:
            continue
        raw = {"track_id": str(track), "artist_id": str(artist), "artist_name": name, "track_title": title,
               "track_url": "https://freemusicarchive.org/music/a/b/c",
               "license_url": "https://creativecommons.org/licenses/by/4.0/", "license_title": "Attribution"}
        if track == 6:
            raw["artist_id"] = "99"
        if track == 9:
            raw["track_url"] = "https://example.com/music/a/b/c"
        if track == 12:
            raw["license_url"] = "https://creativecommons.org/licenses/by-nc/4.0/"
        raw_rows.append([raw[c] for c in raw_cols])
    return header, raw_rows


class FmaAuditTest(unittest.TestCase):
    def test_metadata_audit_excludes_overlap_and_never_outputs_identities(self):
        curated, raw = fixture()
        retained = {}
        result = audit(csv_text(curated), csv_text(raw), ({99}, {4}, {"excluded alias"}), candidate_sink=retained.update)
        self.assertEqual(retained, {1: ("CALIBRATION", 1, "artist a", "Rock"),
                                    2: ("VALIDATION", 2, "artist b", "Rock")})
        self.assertEqual(result["source_tracks"], 12)
        self.assertEqual(result["non_test_tracks"], 11)
        self.assertEqual(result["phases"]["CALIBRATION"], {"candidates": 1, "artist_groups": 1, "genres": {"Rock": 1}})
        self.assertEqual(result["phases"]["VALIDATION"], {"candidates": 1, "artist_groups": 1, "genres": {"Rock": 1}})
        self.assertEqual(result["excluded"], {"freetzan_overlap": 2, "cross_phase_artist_or_name": 1,
            "raw_curated_disagreement": 1, "missing_source_reference": 1, "missing_raw_identity": 1,
            "outside_conservative_license_subset": 1, "ambiguous_duplicate_label": 2})
        self.assertFalse(result["audio_authorized"])
        self.assertTrue(result["test_sealed"])
        self.assertNotIn("Sealed", str(result))
        self.assertNotIn("Artist A", str(result))

    def test_rejects_duplicate_source_rows_and_bad_schema(self):
        curated, raw = fixture()
        for broken, other in ((curated + [curated[-1]], raw), (curated, raw + [raw[-1]]),
                              (curated[:2] + [["wrong"] + curated[2][1:]] + curated[3:], raw)):
            with self.assertRaises(ValueError):
                audit(csv_text(broken), csv_text(other), (set(), set(), set()))

    def test_exclusion_inventory_includes_every_phase(self):
        fields = sorted(FIELDS)
        rows = [fields]
        for track, artist, split in ((1, 5, "train"), (2, 6, "valid"), (3, 7, "test")):
            row = {f: "" for f in fields}
            row.update(track_id=str(track), artist_id=str(artist), artist_name=f" Artist {artist} ", split=split)
            rows.append([row[f] for f in fields])
        self.assertEqual(denylist(csv_text(rows)), ({1, 2, 3}, {5, 6, 7}, {"artist 5", "artist 6", "artist 7"}))

    def test_license_url_and_title_must_agree(self):
        by = "https://creativecommons.org/licenses/by/4.0/"
        self.assertTrue(compatible_license("Attribution 4.0 International", by))
        self.assertFalse(compatible_license("Attribution-NonCommercial 4.0 International", by))
        self.assertFalse(compatible_license("Attribution 3.0 Unported", by))
        self.assertFalse(compatible_license("Attribution-ShareAlike 4.0 International", by))
        self.assertTrue(compatible_license("CC0 1.0 Universal", "https://creativecommons.org/publicdomain/zero/1.0/"))
        self.assertFalse(compatible_license("CC0", by))
        self.assertFalse(compatible_license("Attribution", "https://example.com/licenses/by/4.0/"))

    def test_untrusted_archive_checksum_and_member_are_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "metadata.zip"
            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("fma_metadata/tracks.csv", "example")
            with self.assertRaises(ValueError):
                archive_digests(path)
            with zipfile.ZipFile(path) as zf:
                with self.assertRaises(ValueError):
                    member(zf, "fma_metadata/raw_tracks.csv")
                with member(zf, "fma_metadata/tracks.csv") as stream:
                    self.assertEqual(stream.read(), "example")


if __name__ == "__main__":
    unittest.main()

import unittest

from aria_index_specialist_metadata_pilot import (
    apple_hint, evaluate_artist, jazz_match, specialist_id,
)

A = "01234567-89ab-4cde-8fab-0123456789ab"
G = "01234567-89ab-4cde-8fab-0123456789ac"
R = "01234567-89ab-4cde-8fab-0123456789ad"


class FakeMB:
    def __init__(self, artist):
        self.artist = artist

    def get(self, path, retries=1):
        return "http200", self.artist, 0


class SpecialistTest(unittest.TestCase):
    def test_strict_source_ids(self):
        self.assertEqual(specialist_id("progarchives", "https://www.progarchives.com/artist.asp?id=12"), "12")
        self.assertEqual(specialist_id("metal_archives", "https://www.metal-archives.com/bands/Fixture/12"), "12")
        self.assertEqual(specialist_id("vocadb", "https://vocadb.net/Ar/12"), "12")
        self.assertIsNone(specialist_id("progarchives", "https://progarchives.com.evil.test/artist.asp?id=12"))
        self.assertIsNone(specialist_id("progarchives", "https://progarchives.com/artist.asp?id=12&id=13"))
        self.assertIsNone(specialist_id("metal_archives", "https://metal-archives.com/artists/Fixture/12"))
        self.assertFalse(apple_hint("https://music.apple.com.example.test/br/artist/12"))

    def test_artist_requires_exact_backlink(self):
        row = {"qid": "Q42", "label": "Fixture", "ids": ["12"], "mbids": [A],
               "genres": ["Progressive rock", "Djent"]}
        mb = {"id": A, "name": "Fixture", "genres": [{"name": "progressive rock", "count": 2}],
              "tags": [], "relations": []}
        self.assertEqual(evaluate_artist("progarchives", row, FakeMB(mb))["status"],
                         "uncorroborated_wikidata_mbid")
        mb["relations"] = [{"url": {"resource": "https://progarchives.com/artist.asp?id=12"}}]
        result = evaluate_artist("progarchives", row, FakeMB(mb))
        self.assertEqual(result["status"], "corroborated")
        self.assertEqual(result["wd_genre_not_in_mb"], ["Djent"])
        mb["relations"].append({"url": {"resource": "https://progarchives.com/artist.asp?id=13"}})
        self.assertEqual(evaluate_artist("progarchives", row, FakeMB(mb))["status"], "source_id_conflict")

    def test_jazz_release_requires_catalog_label_title_credit(self):
        seed = ("Blue Note", "BLP 1517", "Patterns In Jazz", "Gil Melle")
        record = {"status": "Official", "id": R, "release-group": {"id": G}, "title": "Patterns in Jazz",
                  "artist-credit": [{"name": "Gil Mellé", "artist": {"name": "Gil Mellé"}}],
                  "label-info": [{"catalog-number": "BLP-1517", "label": {"name": "Blue Note"}}]}
        self.assertEqual(jazz_match(seed, [record])["release_group_mbid"], G)
        self.assertEqual(jazz_match(seed, [{**record, "title": "Different title"}])["status"],
                         "catalog_metadata_conflict")
        self.assertEqual(jazz_match(seed, [{**record, "status": "Bootleg"}])["status"], "no_exact_release")
        self.assertEqual(jazz_match(seed, [record, {**record, "release-group": {"id": A}}])["status"],
                         "ambiguous_group")


if __name__ == "__main__":
    unittest.main()

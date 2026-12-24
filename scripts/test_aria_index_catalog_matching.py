import unittest

from aria_index_catalog_matching import (
    album_compatible,
    classify_baseline_inconclusive,
    credits_compatible,
    fold,
    match_identity,
    primary_credit,
    search_queries,
    titles_compatible,
)


def evidence(**kwargs):
    base = {
        "title": "Anh chưa từng biết",
        "credit": "Mỹ Tâm",
        "isrcs": ["VNA0A1234567"],
        "duration_ms": 240000,
        "release_titles": ["Tâm 9"],
        "linked_song_ids": [],
    }
    base.update(kwargs)
    return base


def song(**kwargs):
    base = {
        "id": "111",
        "title": "Anh chưa từng biết",
        "artist": "Mỹ Tâm",
        "isrc": "VNA0A1234567",
        "duration_ms": 240500,
        "album": "Tâm 9",
        "genre_names": ["Pop"],
        "store_url": "https://music.apple.com/br/album/x/1?i=111",
    }
    base.update(kwargs)
    return base


class MatchingTest(unittest.TestCase):
    def test_vietnamese_diacritics_fold_to_ascii(self):
        self.assertEqual(fold("Mỹ Tâm"), "my tam")
        self.assertEqual(fold("Đừng Làm Trái Tim Anh Đau"), "dung lam trai tim anh dau")
        self.assertTrue(titles_compatible("Anh chưa từng biết", "Anh chua tung biet"))
        self.assertTrue(credits_compatible("Mỹ Tâm", "My Tam"))

    def test_exact_isrc_confirms_despite_store_title_and_credit(self):
        result = match_identity(
            evidence(
                title="PrizeFighter",
                credit="Trisha Yearwood feat. Kelly Clarkson",
                isrcs=["US6XF1400050"],
                duration_ms=247773,
            ),
            [song(
                id="1836052177",
                title="Prizefighter (feat. Kelly Clarkson)",
                artist="Trisha Yearwood",
                isrc="US6XF1400050",
                duration_ms=247773,
            )],
        )
        self.assertEqual(result["identity_status"], "AMS_ISRC_MATCH")
        self.assertEqual(result["cause"], "isrc")

    def test_exact_isrc_survives_duration_disagreement(self):
        result = match_identity(
            evidence(title="Moan (Trentemøller remix)", credit="Trentemøller",
                     isrcs=["DEL020620082"], duration_ms=495000),
            [song(title="Moan (Trentemøller Remix)", artist="Trentemøller",
                  isrc="DEL020620082", duration_ms=445390)],
        )
        self.assertEqual(result["identity_status"], "AMS_ISRC_MATCH")
        self.assertEqual(result["cause"], "isrc_duration_disagrees")

    def test_leading_article_and_feat_title_are_compatible(self):
        self.assertTrue(credits_compatible("Commodores", "The Commodores"))
        self.assertTrue(titles_compatible("Beautiful Pain", "Beautiful Pain (feat. Sheryl Crow)"))

    def test_apple_link_confirms_when_duration_is_within_five_seconds(self):
        result = match_identity(
            evidence(isrcs=[], linked_song_ids=["111"], duration_ms=240000),
            [],
            linked_rows=[song(isrc="", duration_ms=244000)],
        )
        self.assertEqual(result["identity_status"], "AMS_EXPLICIT_LINK_MATCH")

    def test_feat_credit_and_primary_artist(self):
        self.assertEqual(primary_credit("Nervosa feat. Guilherme Miranda"), "Nervosa")
        self.assertTrue(credits_compatible("Nervosa feat. Guilherme Miranda", "Nervosa"))
        self.assertTrue(credits_compatible("Northlane feat. Rory Rodriguez of Dayseeker", "Northlane"))

    def test_version_suffix_keeps_core_title(self):
        self.assertTrue(titles_compatible("Goddamn Electric (2020 Terry Date mix)", "Goddamn Electric"))
        self.assertTrue(titles_compatible("Dark Solitaire (instrumental)", "Dark Solitaire (Instrumental)"))

    def test_isrc_match_is_strong_across_editions(self):
        result = match_identity(evidence(), [song(album="Compilation")])
        self.assertEqual(result["identity_status"], "AMS_ISRC_MATCH")
        self.assertTrue(result["strong"])

    def test_explicit_link_without_isrc_is_strong(self):
        result = match_identity(
            evidence(isrcs=[], linked_song_ids=["222"]),
            [],
            linked_rows=[song(id="222", isrc=None)],
        )
        self.assertEqual(result["identity_status"], "AMS_EXPLICIT_LINK_MATCH")

    def test_unique_metadata_is_not_strong(self):
        result = match_identity(evidence(isrcs=[]), [song(isrc=None)])
        self.assertEqual(result["identity_status"], "AMS_METADATA_ONLY")
        self.assertFalse(result["strong"])
        self.assertEqual(result["cause"], "missing_isrc")

    def test_isrc_mismatch_with_unique_metadata_stays_unproven(self):
        result = match_identity(evidence(), [song(isrc="USRC17607839")])
        self.assertEqual(result["identity_status"], "AMS_METADATA_ONLY")
        self.assertEqual(result["cause"], "isrc_mismatch")

    def test_album_and_duration_break_ties(self):
        rows = [
            song(id="1", album="Other", duration_ms=241000, isrc=None),
            song(id="2", album="Tâm 9", duration_ms=240100, isrc=None),
        ]
        result = match_identity(evidence(isrcs=[]), rows)
        self.assertEqual(result["identity_status"], "AMS_METADATA_ONLY")
        self.assertEqual(result["ams_id"], "2")

    def test_ambiguous_candidates_remain_inconclusive(self):
        rows = [
            song(id="1", album="Tâm 9", duration_ms=240000, isrc=None),
            song(id="2", album="Tâm 9", duration_ms=240000, isrc=None),
        ]
        result = match_identity(evidence(isrcs=[]), rows)
        self.assertEqual(result["identity_status"], "AMS_INCONCLUSIVE")
        self.assertEqual(result["cause"], "ambiguous_candidates")

    def test_duration_mismatch_is_no_proof(self):
        result = match_identity(evidence(isrcs=[]), [song(isrc=None, duration_ms=260000)])
        self.assertEqual(result["identity_status"], "AMS_NO_PROOF")
        self.assertEqual(result["cause"], "duration_mismatch")

    def test_incomplete_ams_search_is_infra_failure(self):
        result = match_identity(evidence(), [], search_complete=False)
        self.assertEqual(result["identity_status"], "AMS_INFRA_FAILURE")
        self.assertEqual(result["cause"], "ams_search_incomplete")
        self.assertFalse(result["strong"])

    def test_empty_complete_search_is_catalog_absence(self):
        result = match_identity(evidence(), [], search_complete=True)
        self.assertEqual(result["identity_status"], "AMS_NO_PROOF")
        self.assertEqual(result["cause"], "catalog_br_absent")

    def test_unresolved_apple_link_after_complete_search_is_no_proof(self):
        result = match_identity(evidence(linked_song_ids=["999"]), [], search_complete=True)
        self.assertEqual(result["identity_status"], "AMS_NO_PROOF")
        self.assertEqual(result["cause"], "ams_link_unresolved")

    def test_search_queries_include_isrc_and_primary_credit(self):
        queries = search_queries("Until the Very End", "Nervosa feat. Guilherme Miranda", ["BRABC1234567"])
        self.assertIn("Until the Very End Nervosa", queries)
        self.assertIn("BRABC1234567", queries)

    def test_baseline_503_cause(self):
        self.assertEqual(
            classify_baseline_inconclusive({"identity_status": "MB_INCONCLUSIVE", "mb_http": "http503"}),
            "mb_http_503",
        )
        self.assertEqual(
            classify_baseline_inconclusive({
                "identity_status": "AMS_INCONCLUSIVE", "mb_http": "http200", "search_complete": True,
            }),
            "ams_link_unresolved",
        )

    def test_album_compatible_ignores_punctuation(self):
        self.assertTrue(album_compatible(["Master of Puppets"], "Master of Puppets (Remastered)"))


if __name__ == "__main__":
    unittest.main()

import unittest
from aria_fairygaze_apple_audit import Audit, check, parse_apple_url, duration_ms

def row(**kw):
    x={"source":"applemusic","track_id":"123","release_id":"987",
       "track_url":"https://music.apple.com/br/album/title/987?i=123",
       "release_url":"https://music.apple.com/br/album/title/987",
       "artist_name":"Artist","artist_key":"applemusic:name:artist",
       "title":"Title","album":"Album","duration":"3:01","identity_key":"not_evidence"}
    x.update(kw);return x

def baseline(rows):
    return {"scope":"typed_offline_provider_identity_hints_not_availability",
            "summary":{"queue_distinct":15821},"recordings":rows}

def rec(mbid="mb1",ids=None,credit="Artist",title="Title",duration=181000):
    return {"mbid":mbid,"linked_song_ids":ids or [],"credit":credit,"title":title,"duration_ms":duration}

class FairygazeAppleAuditTest(unittest.TestCase):
    def test_song_album_and_artist_are_separate(self):
        self.assertEqual(parse_apple_url(row()["track_url"]),("song","123","987","br"))
        self.assertEqual(parse_apple_url(row()["release_url"]),("album","987",None,"br"))
        self.assertEqual(parse_apple_url("https://music.apple.com/br/artist/test/42"),("artist","42",None,"br"))
    def test_reject_host_credentials_duplicate_ids(self):
        for url in ("https://music.apple.com.evil/br/album/x/987?i=123",
                    "https://user@music.apple.com/br/album/x/987?i=123",
                    "https://music.apple.com:443/br/album/x/987?i=123",
                    "https://music.apple.com/br/album/x/987?i=123&i=456",
                    "https://music.apple.com/br/album/x/987?i="):
            self.assertIsNone(parse_apple_url(url))
    def test_duration(self):
        self.assertEqual(duration_ms("3:01"),181000)
        self.assertEqual(duration_ms("1:02:03"),3723000)
        for d in ("3:60","",None,"0:00","3:1"):
            self.assertIsNone(duration_ms(d))
    def test_strict_typed_consistency(self):
        self.assertEqual(check(row())[1],"valid")
        for changes,reason in [({"source":"deezer"},"wrong_source"),({"track_id":"987"},"track_url_conflict"),
                              ({"release_id":"999"},"track_url_conflict"),
                              ({"release_url":"https://music.apple.com/us/album/x/987"},"storefront_conflict"),
                              ({"release_url":"https://music.apple.com/br/artist/x/987"},"release_url_conflict"),
                              ({"artist_name":""},"metadata_incomplete")]:
            self.assertEqual(check(row(**changes))[1],reason)
    def test_exact_id_and_conflict(self):
        audit=Audit(baseline([rec(ids=["123"])]))
        audit.observe(row());audit.observe(row(title="Other"))
        s=audit.summary()
        self.assertEqual(s["direct_metadata_disagrees_pairs"],1)
        self.assertEqual(s["direct_metadata_agrees_pairs"],0)
        self.assertEqual(s["conflicting_song_ids"],1)
    def test_candidates_are_only_sample_unique(self):
        audit=Audit(baseline([rec()]))
        audit.observe(row()); self.assertEqual(audit.summary()["unlinked_unique_in_sample_only"],1)
        audit.observe(row(track_id="124",track_url="https://music.apple.com/br/album/title/987?i=124"))
        self.assertEqual(audit.summary()["ambiguous_or_conflicting_candidates"],1)
    def test_shared_candidate_is_ambiguous(self):
        audit=Audit(baseline([rec("mb1"),rec("mb2")]))
        audit.observe(row())
        self.assertEqual(audit.summary()["unlinked_unique_in_sample_only"],0)
        self.assertEqual(audit.summary()["ambiguous_or_conflicting_candidates"],2)
    def test_name_artist_key_never_turns_into_artist_id(self):
        audit=Audit(baseline([]));audit.observe(row())
        self.assertEqual(audit.summary()["artist_key_name_namespace"],1)

if __name__=="__main__":
    unittest.main()

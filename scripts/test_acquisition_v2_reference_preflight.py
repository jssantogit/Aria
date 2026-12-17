import copy
import unittest
from acquisition_v2_reference_preflight import CASES, preflight

class ReferencePreflightTest(unittest.TestCase):
    def setUp(self):
        self.case = "seventeen_very_nice"
        spec = CASES[self.case]
        self.mb = {"release": spec["release"], "group": spec["group"], "tracks": []}
        self.source = {"release_key": spec["source_candidate"], "tracks": []}
        for pos in range(1,16):
            row = {"disc": 1, "position": pos, "title": f"Track {pos}",
                   "artist": "Artist", "seconds": 192}
            if pos == spec["target"]:
                row.update(title=spec["target_titles"][0], artist=spec["target_artist"])
            self.mb["tracks"].append(dict(row, recording=f"11111111-1111-4111-8111-{pos:012d}",
                                         track=f"22222222-2222-4222-8222-{pos:012d}"))
            self.source["tracks"].append(dict(row, track_key=str(pos)))

    def test_alignment_never_claims_proof(self):
        self.assertEqual("METADATA_ALIGNED_NOT_PROOF",preflight(self.case,self.mb,self.source))

    def test_observed_alias_is_bound_to_all_three_ids(self):
        a, b = self.mb["tracks"][1], self.source["tracks"][1]
        a.update(title="NICE VERY NICE", recording="e187d542-8850-4169-9544-734fa6866555",
                 track="802c0b08-8f2f-4a7f-ab07-40aa1e7576b0")
        b.update(title="VERY NICE", track_key="1130828898")
        self.assertEqual("METADATA_ALIGNED_NOT_PROOF", preflight(self.case,self.mb,self.source))
        for row, field, wrong in (
            (a, "recording", "33333333-3333-4333-8333-000000000002"),
            (a, "track", "44444444-4444-4444-8444-000000000002"),
            (b, "track_key", "1130828899"),
            (b, "title", "VERY NICE (Live)"),
        ):
            original = row[field]
            row[field] = wrong
            self.assertEqual("LABEL_MISMATCH", preflight(self.case,self.mb,self.source))
            row[field] = original

    def test_target_identity_is_pinned(self):
        self.mb["tracks"][1]["title"]="Other song"
        self.source["tracks"][1]["title"]="Other song"
        self.assertEqual("TARGET_IDENTITY_MISMATCH",preflight(self.case,self.mb,self.source))

    def test_partial_and_reordered_are_rejected(self):
        other=copy.deepcopy(self.source)
        other["tracks"]=other["tracks"][:4]
        self.assertEqual("INCOMPLETE_EDITION",preflight(self.case,self.mb,other))
        other=copy.deepcopy(self.source)
        other["tracks"].reverse()
        self.assertEqual("POSITION_MISMATCH",preflight(self.case,self.mb,other))

    def test_duplicate_and_version_conflict(self):
        other=copy.deepcopy(self.source)
        other["tracks"][1]["track_key"]="1"
        self.assertEqual("DUPLICATE_IDENTITY",preflight(self.case,self.mb,other))
        other=copy.deepcopy(self.source)
        other["tracks"][1]["title"]+=" (Chinese Version)"
        self.assertEqual("LABEL_MISMATCH",preflight(self.case,self.mb,other))

    def test_exo_ep_not_full_album(self):
        spec=CASES["exo_love_shot"]
        mb=dict(self.mb,release=spec["release"],group=spec["group"])
        source=dict(self.source,release_key="itunes:US:1446231540")
        self.assertEqual("KNOWN_PARTIAL_EDITION",preflight("exo_love_shot",mb,source))
        source["release_key"]="itunes:US:unknown"
        self.assertEqual("SOURCE_EDITION_UNVERIFIED",preflight("exo_love_shot",mb,source))

    def test_wrong_release_and_duration(self):
        mb=dict(self.mb,release=CASES["exo_love_shot"]["release"])
        self.assertEqual("WRONG_CANONICAL_EDITION",preflight(self.case,mb,self.source))
        other=copy.deepcopy(self.source)
        other["tracks"][0]["seconds"]=201
        self.assertEqual("DURATION_MISMATCH",preflight(self.case,self.mb,other))

if __name__ == "__main__":
    unittest.main()

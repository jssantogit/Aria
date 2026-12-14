import io
import unittest
from catalog_musicbrainz_editorial_gap_audit import (
    ROUTES, build_report, summarize_core, summarize_tags,
)

class GapAuditTest(unittest.TestCase):
    def test_candidate_scope_remains_review_only(self):
        gid="13e409d0-fe4a-4dd4-a957-6e06462b085f"
        report=build_report("20261210-162346",{"melodic trance":("melodic trance",gid)}, {},
                            {"uplifting trance"},{"uplifting trance":{"recording_tag":{"positive":15,"two_or_more":4}}})
        self.assertEqual(len(ROUTES),len(report["categories"]))
        self.assertEqual(0,report["shards_approved"])
        row=next(r for r in report["categories"] if r["route"]=="uplifting trance")
        exact,alternate=row["candidates"][:2]
        self.assertIsNone(exact["official_mbid"])
        self.assertTrue(exact["community_tag_exists"])
        self.assertEqual(15,exact["association_counts"]["recording_tag"]["positive"])
        self.assertEqual(gid,alternate["official_mbid"])
        self.assertEqual("review_required",alternate["publication_status"])

    def test_alias_retains_search_hint_and_ended_flags(self):
        gid="13e409d0-fe4a-4dd4-a957-6e06462b085f"
        genre=f"1\t{gid}\tmelodic trance\t\t0\t\n".encode()
        alias=[b"1",b"1",b"uplifting trance",b"\\N",b"0",b"\\N",b"2",
               b"uplifting trance",b"\\N",b"\\N",b"\\N",b"\\N",b"\\N",b"\\N",b"f",b"t"]
        def tables(_,wanted):
            self.assertEqual({"genre","genre_alias"},wanted)
            yield "genre_alias",io.BytesIO(b"\t".join(alias)+b"\n")
            yield "genre",io.BytesIO(genre)
        official,aliases=summarize_core(None,tables,lambda p:p.decode(),int)
        self.assertEqual(gid,official["melodic trance"][1])
        self.assertEqual("2",aliases["uplifting trance"][0]["alias_type_id"])
        self.assertTrue(aliases["uplifting trance"][0]["ended"])

    def test_exact_tag_counts_distinguish_entities(self):
        def tables(_,wanted):
            yield "tag",io.BytesIO(b"1\tprogressive death metal\t0\n2\tdeath metal\t0\n")
            yield "recording_tag",io.BytesIO(b"4\t1\t2\t0\n5\t1\t-1\t0\n6\t1\t1\t0\n7\t2\t3\t0\n")
            yield "artist_tag",io.BytesIO(b"4\t1\t3\t0\n")
            yield "release_tag",io.BytesIO(b"")
            yield "release_group_tag",io.BytesIO(b"")
        found,counts=summarize_tags(None,tables,lambda s,n:(r.rstrip(b"\n").split(b"\t") for r in s),
                                    lambda p:p.decode(),int,None,None)
        self.assertEqual({"progressive death metal"},found)
        self.assertEqual({"positive":2,"two_or_more":1},counts["progressive death metal"]["recording_tag"])
        self.assertEqual({"positive":1,"two_or_more":1},counts["progressive death metal"]["artist_tag"])

if __name__=="__main__":
    unittest.main()

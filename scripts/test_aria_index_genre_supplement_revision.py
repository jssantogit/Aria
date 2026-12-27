import unittest
from uuid import UUID
import test_aria_index_genre_revision as fixtures
from aria_index_genre_supplement_revision import prepare,merged_rows,merged_expected,capture_track_probes
from aria_index_static_v2 import route_segment

class SupplementRevisionTest(fixtures.RevisionTest):
    def test_capture_exact_pages_not_tail_heuristic(self):
        rows=[{"identity":{"id":str(i)},"evidence":"direct_recording_membership"} for i in range(103)]
        rows[5]["evidence"]="musicbrainz_signed_community_tag"
        rows[51]["evidence"]="inferred_from_signed_artist_tag"
        probes={};route="genre/test/tracks"
        self.assertEqual(list(capture_track_probes(iter(rows),route,"raw black metal",probes)),rows)
        self.assertEqual((probes[route]["signed"]["page"],probes[route]["signed"]["row"]),(0,5))
        self.assertEqual((probes[route]["inferred"]["page"],probes[route]["inferred"]["row"]),(1,1))
        self.assertEqual(probes[route]["inferred"]["identity"],rows[51]["identity"])
    def test_reconcile_exact_identity_and_provenance(self):
        self.db.execute("ATTACH DATABASE ':memory:' AS supp")
        self.db.executescript("""
          CREATE TABLE supp.source_claim(route,kind,mbid,entity,source,votes,detail);
          CREATE TABLE supp.artist_support(route,artist,support,sample,agreement_bp,PRIMARY KEY(route,artist));
          CREATE TABLE supp.supp_recording(route,entity,mbid,evidence,source_votes,artist,artist_mbid,PRIMARY KEY(route,entity));
          CREATE TABLE supp.supp_artist(route,entity,mbid,evidence,source_votes,artist,artist_mbid,PRIMARY KEY(route,entity));
          CREATE TABLE supp.supp_group(route,entity,mbid,evidence,source_votes,artist,artist_mbid,PRIMARY KEY(route,entity));
        """)
        def sup(table,num,uid,evidence,vote=None):
            self.db.execute(f"INSERT INTO supp.supp_{table} VALUES('rock',?,?,?,?,NULL,NULL)",
                            (num,UUID(int=uid).bytes,evidence,vote))
        direct="musicbrainz_signed_community_tag"
        # 1 original direct: must be retained even with overlapping source evidence.
        sup("recording",1,1,direct,2)
        # 24 already induced: upgraded, not duplicated. 25 negative: no stale induction.
        sup("recording",24,24,direct,4)
        self.db.execute("INSERT INTO supp.source_claim VALUES('rock','recording',?,25,'musicbrainz_signed_community_tag',-1,'{}')",(UUID(int=25).bytes,))
        # 26 is new, formerly contextual. 27 is genuinely new. 28 rejected by signed negative.
        sup("recording",26,26,"inferred_from_tagged_release_group")
        sup("recording",27,27,direct,1)
        sup("recording",28,28,"inferred_from_signed_artist_tag")
        self.db.execute("INSERT INTO supp.source_claim VALUES('rock','recording',?,28,'musicbrainz_signed_community_tag',0,'{}')",(UUID(int=28).bytes,))
        self.db.execute("INSERT INTO mbctx.route_recording_context VALUES('rock',26,2,1,'artist_direct_positive',1,NULL,NULL,0)")
        sup("artist",2,101,"musicbrainz_signed_artist_json_tag",5)
        sup("group",1,201,direct,3)
        sup("group",2,202,"inferred_from_signed_artist_tag")
        self.db.commit()
        self.db.execute("PRAGMA query_only=ON")
        stats=prepare(self.db)
        self.assertEqual(self.db.execute("PRAGMA query_only").fetchone()[0],1)
        self.assertEqual(stats["tracks"],dict(prior_inferred_overridden_or_excluded=2,supplemental_rows=3))
        rows=list(merged_rows(self.db,self.m,"rock","tracks"))
        ids={r["title"]:r for r in rows}
        self.assertEqual(len(rows),26)
        self.assertEqual(len(ids),len(rows))
        self.assertEqual(ids["1"]["evidence"],"direct_recording_membership")
        self.assertEqual(ids["24"]["evidence"],direct)
        self.assertEqual(ids["24"]["source_votes"],4)
        self.assertEqual(ids["26"]["evidence"],"inferred_from_tagged_release_group")
        self.assertNotIn("25",ids);self.assertNotIn("28",ids)
        self.assertEqual([r["title"] for r in merged_rows(self.db,self.m,"rock","related_artists")],["25"])
        self.assertFalse(list(merged_rows(self.db,self.m,"rock","related_releases")))
        artist=list(merged_rows(self.db,self.m,"rock","artists"))
        self.assertEqual(len(artist),2);self.assertEqual(artist[-1]["evidence"],"musicbrainz_signed_artist_json_tag")
        self.assertEqual([r["evidence"] for r in merged_rows(self.db,self.m,"rock","albums")],[direct])
        self.assertEqual([r["evidence"] for r in merged_rows(self.db,self.m,"rock","singles_eps")],["inferred_from_direct_artist_genre"])
        counts=merged_expected(self.db,"genre");prefix="genre/"+route_segment("rock")+"/"
        for sec in ("tracks","artists","albums","singles_eps","related_releases","related_artists"):
            self.assertEqual(counts[prefix+sec],len(list(merged_rows(self.db,self.m,"rock",sec))),sec)
if __name__=="__main__":unittest.main()

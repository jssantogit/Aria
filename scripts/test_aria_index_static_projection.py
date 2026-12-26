import tempfile,unittest
from pathlib import Path
from aria_index_static_projection import project
from test_aria_index_global_catalog_query import GlobalCatalogTest
from test_aria_index_query_bank import QueryTest
class ProjectionTest(unittest.TestCase):
    def test_whole_global_projection(self):
        f=GlobalCatalogTest();f.setUp()
        try:
            with tempfile.TemporaryDirectory() as td:
                m=dict(f.m,generation="a"*64)
                proof=project(f.db,m,"b"*64,"catalog",Path(td)/"out")
                self.assertEqual(proof["section_totals"]["recordings"],22)
                self.assertEqual(proof["section_totals"]["videos"],5)
                self.assertEqual(proof["section_totals"]["discogs_titles"],4)
                self.assertTrue(proof["independent_counts_equal"])
        finally:f.tearDown()
    def test_complete_genre_sections_including_empty(self):
        f=QueryTest();f.setUp()
        try:
            f.db.executescript("""
            ALTER TABLE bank.route ADD COLUMN genre_mbid BLOB;
            CREATE TABLE bank.route_artist(route,artist,artist_mbid,direct_votes,inference_class,inference_support,inference_sample,agreement_bp);
            CREATE TABLE base.disc_artist(id,mbid,name);
            CREATE TABLE bank.route_release_group(route,release_group,release_group_mbid,direct_votes);
            CREATE TABLE base.disc_group(id,mbid,title,credit_id,primary_type,first_year,first_month,first_day);
            CREATE TABLE base.disc_group_type(id,name);
            CREATE TABLE dcctx.dc_route_release(route,release_id,style_labels,genre_labels);
            CREATE TABLE base.dc_release(id,title,released,artist_ids,genres,styles);
            """)
            m=dict(f.m,generation="a"*64,components={k:{} for k in ("base","bank","mbctx","dcctx")})
            with tempfile.TemporaryDirectory() as td:
                p=project(f.db,m,"b"*64,"genre",Path(td)/"out")
                self.assertEqual(p["section_totals"]["tracks"],23)
                self.assertEqual(p["section_totals"]["related_releases"],1)
                self.assertEqual(p["section_totals"]["related_artists"],1)
                self.assertEqual(p["section_totals"]["discogs_titles"],4)
                self.assertEqual(p["first_and_last_verified"],18)
        finally:f.tearDown()
if __name__=="__main__":unittest.main()

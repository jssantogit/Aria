import tempfile,unittest
from pathlib import Path
from aria_index_static_entities import project_entities,merge_parts,PARTS,batch_sql
from aria_index_static_v2 import get_page
from aria_source_index import read
from test_aria_index_entity_query import EntityQueryTest,uid
class StaticEntitiesTest(unittest.TestCase):
    def test_full_sections_ranges_and_direct_query_parity(self):
        f=EntityQueryTest();f.setUp()
        try:
            with tempfile.TemporaryDirectory() as td:
                p=Path(td)/"out";m=dict(f.m,generation="a"*64)
                proof=project_entities(f.db,m,"b"*64,p,block=3,sample_stride=1)
                self.assertEqual(proof["section_totals"],dict(artist_recordings=14,artist_release_groups=2,group_editions=2,edition_tracks=3,recording_aliases=1,recording_edition_titles=1,recording_isrcs=2))
                root=read(p/"catalog-root-v2.json")
                route="entity/musicbrainz_release/"+uid(700)+"/edition_tracks"
                self.assertEqual(get_page(p,root,route)["rows"][-1]["base_recording_mbid"],None)
                self.assertEqual(get_page(p,root,"entity/musicbrainz_release/"+uid(800)+"/edition_tracks")["total"],0)
                self.assertTrue(proof["independent_counts_equal"])
        finally:f.tearDown()
    def test_sparse_alias_query_drives_bounded_index(self):
        f=EntityQueryTest();f.setUp()
        try:
            plan=" ".join(r[-1] for r in f.db.execute("EXPLAIN QUERY PLAN "+batch_sql("recording_aliases"),(1,2000,0)))
            self.assertIn("mb_explicit_alias_entity",plan)
            self.assertIn("entity_id>?",plan); self.assertIn("entity_id<?",plan)
        finally:f.tearDown()
    def test_partition_merge_preserves_every_route_and_rejects_missing(self):
        f=EntityQueryTest();f.setUp()
        try:
            with tempfile.TemporaryDirectory() as td:
                d=Path(td);m=dict(f.m,generation="a"*64);parts={part:d/part for part in PARTS}
                full=d/"full";expected=project_entities(f.db,m,"b"*64,full,block=3,sample_stride=1)
                for part,p in parts.items():project_entities(f.db,m,"b"*64,p,block=3,sample_stride=1,part=part)
                with self.assertRaises(Exception):merge_parts({"artist":parts["artist"]},d/"incomplete")
                merged=d/"merged";got=merge_parts(parts,merged)
                self.assertEqual(got["section_totals"],expected["section_totals"])
                self.assertEqual(got["route_counts_by_section"],expected["route_counts_by_section"])
                self.assertEqual(got["merged_boundary_checks"],6)
                root=read(merged/"catalog-root-v2.json");original=read(full/"catalog-root-v2.json")
                routes=[("musicbrainz_artist",17,"artist_recordings"),("musicbrainz_artist",18,"artist_release_groups"),
                        ("musicbrainz_recording",200,"recording_aliases"),("musicbrainz_recording",200,"recording_edition_titles"),
                        ("musicbrainz_recording",200,"recording_isrcs"),("musicbrainz_release_group",101,"group_editions"),
                        ("musicbrainz_release",700,"edition_tracks"),("musicbrainz_release",800,"edition_tracks")]
                for ns,i,section in routes:
                    route="entity/"+ns+"/"+uid(i)+"/"+section
                    self.assertEqual(get_page(merged,root,route),get_page(full,original,route))
        finally:f.tearDown()
if __name__=="__main__":unittest.main()

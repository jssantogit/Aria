import tempfile,unittest
from pathlib import Path
from aria_index_static_entities import project_entities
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
if __name__=="__main__":unittest.main()

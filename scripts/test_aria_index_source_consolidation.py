import sqlite3,unittest
from aria_index_source_consolidation import status,name_key
class ConsolidationTest(unittest.TestCase):
    def test_status_never_equates_name_only(self):
        self.assertEqual(status("exact_source_artist_link",1,1),"likely_metadata_overlap")
        self.assertEqual(status("exact_source_artist_link",2,1),"possible_title_overlap")
        self.assertEqual(status("exact_source_artist_link",0,0),"linked_artist_new_title_candidate")
        self.assertEqual(status("unique_name_nomination",1,1),"name_nomination_possible_overlap")
        self.assertEqual(name_key("Artist (2)"),"artist")

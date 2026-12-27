import unittest
from aria_index_release_format_evidence import classify_types,relation_kind
class EvidenceTest(unittest.TestCase):
    def test_multi_type(self):self.assertEqual(classify_types(["Live","Compilation","Remix","Album"]),["compilation","live","remix"])
    def test_no_title_heuristic(self):self.assertEqual(classify_types(["live at the arena","greatest hits","remastered"]),[])
    def test_reissue_distinct_from_remaster(self):
        self.assertEqual(relation_kind("Reissue"),"reissue")
        self.assertEqual(relation_kind("remaster"),"remaster")
        self.assertIsNone(relation_kind("cover"))

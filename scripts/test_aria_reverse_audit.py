import unittest
from aria_reverse_audit import decide

class Decisions(unittest.TestCase):
    def test_evidence(self):
        for owners,native,verified,similar,videos,status in [
            ({1,2},1,{1},set(),set(),"shared_isrc"),
            ({1},2,{1},set(),set(),"id_conflict"),
            ({1},None,{1},set(),set(),"verified_isrc"),
            (set(),1,{1},set(),set(),"verified_native"),
            ({1},None,{2},set(),set(),"id_metadata_disagreement"),
            ({1},None,set(),set(),{1},"video_only_id"),
            (set(),None,{1},set(),set(),"unique_metadata_candidate"),
            (set(),None,{1,2},set(),set(),"multiple_metadata_candidates"),
            (set(),None,set(),{1},set(),"partial_metadata"),
            (set(),None,set(),set(),set(),"no_match")
        ]:
            with self.subTest(status=status):
                self.assertEqual(decide(owners,native,native is not None,verified,similar,videos),status)
        self.assertEqual(decide({1},None,True,{1},set(),set()),"native_outside_snapshot")

if __name__=="__main__":unittest.main()

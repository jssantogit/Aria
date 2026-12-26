import unittest
from aria_index_title_bridge import normalized_title,choose
class TitleBridgeTest(unittest.TestCase):
    def test_prefix_and_editions(self):
        self.assertEqual(normalized_title("NewJeans NewJeans Get Up","NewJeans"),"get up")
        self.assertEqual(normalized_title("NewJeans 2nd EP 'Get Up'","NewJeans",True),"get up")
        self.assertEqual(normalized_title("NewJeans","NewJeans"),"newjeans")
        self.assertEqual(normalized_title("NewJeans - NewJeans","NewJeans"),"newjeans")
        self.assertEqual(normalized_title("NewJeansish Song","NewJeans"),"newjeansish song")
        self.assertNotEqual(normalized_title("Get Up (Live)","NewJeans"),normalized_title("Get Up","NewJeans"))
    def test_metadata_match_and_conflict(self):
        s={"title":"NewJeans NewJeans Get Up","duration_ms":36000,"isrc":"USABC2300001"}
        row={"title":"Get Up","mbid":"one","duration":36001,"isrcs":{"USABC2300001"},"albums":{"Get Up"}}
        status,r,g=choose(s,[row],"NewJeans","NewJeans 2nd EP Get Up",{"USABC2300001":1},True)
        self.assertEqual(status,"isrc_metadata_candidate");self.assertTrue(g)
        twin=dict(row,mbid="two");self.assertEqual(choose(s,[row,twin],"NewJeans","Get Up",{"USABC2300001":2},True)[0],"ambiguous")
        bad=dict(row,isrcs={"USABC2300002"});self.assertEqual(choose(s,[bad],"NewJeans","Get Up",{},True)[0],"isrc_conflict")
        live=dict(row,title="Get Up (Live)");self.assertIsNone(choose(s,[live],"NewJeans","Get Up",{},True)[1])
        self.assertTrue(choose(s,[row],"NewJeans","Get Up",{"USABC2300001":1},False)[0].startswith("artist_name_scope_"))

import unittest
from aria_index_specialist_gap_pilot import safe_id, spec_from, SPECS, exact_doremus
from aria_index_specialist_registry import source_id

class GapPilotTest(unittest.TestCase):
    def test_namespace_and_host(self):
        person=spec_from(SPECS[0]); band=spec_from(SPECS[1]); triple=spec_from(SPECS[2])
        self.assertEqual(source_id(person,"https://africanmusiclibrary.org/artist/Name%20One"),"Name%20One")
        self.assertIsNone(source_id(band,"https://africanmusiclibrary.org/artist/Name%20One"))
        self.assertEqual(source_id(triple,"https://www.abc.net.au/triplejunearthed/artist/example-band/"),"example-band")
        self.assertIsNone(source_id(triple,"https://www.abc.net.au.evil.test/triplejunearthed/artist/example-band/"))
        self.assertTrue(safe_id("Name%20One"));self.assertFalse(safe_id("foo%2Fbar"));self.assertFalse(safe_id("%0A"))
    def test_sameas_scoped(self):
        a="http://data.doremus.org/work/00000000-0000-4000-8000-000000000001"
        b="https://musicbrainz.org/work/00000000-0000-4000-8000-000000000002"
        c="https://musicbrainz.org/work/00000000-0000-4000-8000-000000000003"
        row=lambda x,y: {"source":{"type":"uri","value":x},"mb":{"type":"uri","value":y}}
        self.assertEqual(len(exact_doremus([row(a,b)])[0]),1)
        self.assertEqual(exact_doremus([row(a,b),row(a,c)]),([],1))
        self.assertEqual(exact_doremus([row(a,b.replace("/work/","/artist/"))]),([],0))
if __name__=="__main__": unittest.main()

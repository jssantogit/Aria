import io,unittest
from aria_discogs_census import scan,HLL
class CensusTest(unittest.TestCase):
    def test_counts_leaf_and_editions(self):
        xml=b"""<releases><release id='1'><master_id is_main_release='true'>5</master_id><artists><artist><id>42</id><name>Band</name></artist></artists><tracklist><track><position>A1</position><title>One</title><duration>3:02</duration></track><track><title>Heading</title></track><track><position>A2</position><title>Medley</title><sub_tracks><track><position>A2a</position><title>Two</title><duration>1:00</duration></track></sub_tracks></track></tracklist></release><release id='2'><master_id is_main_release='false'>5</master_id><artists><artist><id>42</id><name>Band</name></artist></artists><tracklist><track><position>A1</position><title>One</title><duration>3:02</duration></track></tracklist></release></releases>"""
        c,e=scan(io.BytesIO(xml));self.assertEqual(c["releases"],2);self.assertEqual(c["positioned_titled_track_occurrences"],3);self.assertEqual(c["representative_track_occurrences"],2);self.assertEqual(e["artist_title_key_estimate"],2)
    def test_hll(self):
        h=HLL()
        for n in range(10000):h.add(str(n).encode())
        self.assertLess(abs(h.estimate()-10000),300)

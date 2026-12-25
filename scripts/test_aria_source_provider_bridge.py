import io,tempfile,unittest
from pathlib import Path
from unittest.mock import patch
from aria_source_provider_bridge import apple_url,project,queue_rows,SNAPSHOT,WIDTH
A="12345678-1234-4234-8234-123456789abc"
B="12345678-1234-4234-8234-123456789abd"
Q={"schema":1,"scope":"precomputed_review_candidates_not_production","snapshot":SNAPSHOT,"base":{"generation":1797380890},"source_index_sha256":"a"*64,"summary":{"queue_rows":1},"rows":[{"mbid":A,"lead_mbid":B,"exact_tag":"rock","votes":3,"source":"test","status":"snapshot_review_candidate_not_runtime_admission","genre_scope":"direct_recording_plus_official_release_group_positive_no_observed_negative"}]}
def row(name,values):
    cells=["0"]*WIDTH[name]
    for i,v in values.items():cells[i]=str(v)
    return ("\t".join(cells)+"\n").encode()
class Contracts(unittest.TestCase):
    def test_typed_apple_link(self):
        self.assertEqual(apple_url(b"https://music.apple.com/br/album/name/13?i=123"),("recording","123"))
        self.assertEqual(apple_url(b"https://music.apple.com/jp/artist/name/456"),("artist","456"))
        self.assertIsNone(apple_url(b"https://music.apple.com/br/album/name/13"))
        self.assertIsNone(apple_url(b"https://music.apple.com.evil/br/song/name/123"))
    def test_conflicting_isrc_and_ended_relation(self):
        data={
            "recording":row("recording",{0:1,1:A,2:"Song",3:7,4:180000,8:"f"}),
            "artist":row("artist",{0:2,1:B,2:"Artist"}),
            "artist_credit_name":row("artist_credit_name",{0:7,1:0,2:2,3:"Artist",4:""}),
            "isrc":row("isrc",{0:1,1:1,2:"USAAA1234567"})+row("isrc",{0:2,1:999,2:"USAAA1234567"}),
            "url":row("url",{0:3,2:"https://music.apple.com/br/song/name/123"})+row("url",{0:4,2:"https://music.apple.com/br/artist/name/456"}),
            "link_type":row("link_type",{0:5,4:"recording",5:"url",6:"streaming",12:"f"})+row("link_type",{0:6,4:"artist",5:"url",6:"streaming",12:"f"}),
            "link":row("link",{0:8,1:5,10:"t"})+row("link",{0:9,1:6,10:"f"}),
            "l_recording_url":row("l_recording_url",{0:1,1:8,2:1,3:3}),
            "l_artist_url":row("l_artist_url",{0:2,1:9,2:2,3:4}),
        }
        with tempfile.TemporaryDirectory() as d,patch("aria_source_provider_bridge.tables",side_effect=lambda *a:((k,io.BytesIO(v)) for k,v in reversed(list(data.items())))):
            result=project(Path("unused"),Q,Path(d))
        self.assertEqual(result["summary"]["ambiguous_isrcs"],1)
        self.assertEqual(result["recordings"][0]["isrcs"],[])
        self.assertEqual(result["recordings"][0]["linked_song_ids"],[])
        self.assertEqual(result["artists"][0]["apple_id"],"456")
        self.assertEqual(result["recordings"][0]["credit"],"Artist")
    def test_reject_non_joint(self):
        with self.assertRaises(ValueError):queue_rows({**Q,"rows":[{**Q["rows"][0],"status":"other"}]})
if __name__=="__main__":unittest.main()

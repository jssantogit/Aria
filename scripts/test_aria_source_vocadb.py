import sqlite3,unittest
from aria_source_vocadb import parse_song,exact_tag,run,import_vocadb,DOC
TAG={"id":42,"name":"rock","categoryName":"Genres"}
SONG={"id":123,"name":"Example","artistString":"Artist feat. Voice","songType":"Original","lengthSeconds":180,"tags":[{"tag":TAG,"count":2}]}
class VocaDbTests(unittest.TestCase):
    def test_exact_song_tag_metadata_only(self):
        r=parse_song(SONG,TAG)
        self.assertEqual(r["native_id"],"123")
        self.assertEqual(r["tag"],"rock")
        self.assertEqual(r["license_url"],DOC)
        self.assertNotIn("pvs",r)
        self.assertIsNone(parse_song({**SONG,"songType":"Cover"},TAG))
        self.assertIsNone(parse_song({**SONG,"tags":[{"tag":{**TAG,"categoryName":"Content"},"count":3}]},TAG))
        self.assertIsNone(parse_song({**SONG,"tags":[{"tag":TAG,"count":0}]},TAG))
    def test_bracketed_tag_query_contract(self):
        from urllib.parse import urlparse,parse_qs
        class Fake:
            def get(self,path):
                if path.startswith("tags/byName/"):
                    return ("http200",TAG) if path.startswith("tags/byName/rock?") else ("http200",{})
                params=parse_qs(urlparse(path).query)
                assert params["tagId[]"]==["42"] and "tagId" not in params
                assert params["fields"]==["Tags"] and params["childTags"]==["false"]
                return "http200",{"items":[SONG]}
        r=run(Fake())
        self.assertEqual(r["summary"]["native_recordings"],1)
    def test_provider_stop(self):
        class Fake:
            def get(self,path):return "http429",None
        self.assertEqual(len(run(Fake())["summary"]["outcomes"]),1)
    def test_import_separate_native_namespace(self):
        db=sqlite3.connect(":memory:")
        r=parse_song(SONG,TAG)
        payload={"schema":1,"source":"vocadb","scope":"direct_native_genre_candidates_not_mb_apple_or_playback","license_url":DOC,"rows":[r]}
        self.assertEqual(import_vocadb(db,payload),1)
        self.assertEqual(db.execute("SELECT source,native_id,tag FROM native_source_genre").fetchone(),("vocadb","123","rock"))
        with self.assertRaises(ValueError):import_vocadb(db,{**payload,"rows":[{**r,"source_url":"https://example.org"}]})
if __name__=="__main__":unittest.main()

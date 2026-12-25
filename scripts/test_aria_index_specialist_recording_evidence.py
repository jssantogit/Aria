import unittest
from aria_index_specialist_recording_evidence import match_recording, confirm_genres, lookup_isrc

class SpecialistTrackProofTest(unittest.TestCase):
    def test_match_and_reject_conflicts(self):
        artist="00000000-0000-4000-8000-000000000001"
        rec={"id":"00000000-0000-4000-8000-000000000002","isrcs":["USABC2400001"],"title":"Title","video":False,
             "length":120000,"artist-credit":[{"artist":{"id":artist}}]}
        track={"isrc":"USABC2400001","title":"Title","duration_ms":120001}
        self.assertEqual(match_recording(track,artist,[rec])[0],rec)
        self.assertIsNone(match_recording(track,artist,[{**rec,"video":True}])[0])
        self.assertIsNone(match_recording(track,artist,[rec,{**rec,"id":"00000000-0000-4000-8000-000000000003"}])[0])
        self.assertIsNone(match_recording({**track,"duration_ms":140000},artist,[rec])[0])

    def test_genre_needs_recording_and_group_and_no_negative(self):
        rec={"genres":[{"name":"djent","count":2}]}
        group={"genres":[{"name":"djent","count":1},{"name":"metal","count":2}]}
        self.assertEqual(confirm_genres(rec,[group],{"djent","metal"})[0],["djent"])
        self.assertEqual(confirm_genres(rec,[],{"djent"})[0],[])
        self.assertEqual(confirm_genres(rec,[{**group,"tags":[{"name":"djent","count":-1}]}],{"djent"})[0],[])

    def test_identifier_lookup_then_expanded_recording(self):
        gid="00000000-0000-4000-8000-000000000002"
        class Client:
            def __init__(self):
                self.calls=[]
            def get(self, path, retries):
                self.calls.append(path)
                if path.startswith("isrc/"):
                    return "http200",{"recordings":[{"id":gid}]},0
                return "http200",{"id":gid},0
        client=Client()
        self.assertEqual(lookup_isrc(client,"USABC2400001")[1],"resolved")
        self.assertEqual(client.calls[0],"isrc/USABC2400001?fmt=json")
        self.assertTrue(client.calls[1].startswith("recording/"+gid+"?fmt=json&inc="))

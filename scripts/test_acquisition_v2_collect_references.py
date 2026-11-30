import unittest
from acquisition_v2_collect_references import itunes, musicbrainz, seconds

class CollectorTest(unittest.TestCase):
    def test_rounding(self):
        self.assertEqual(192, seconds(191600))
        with self.assertRaises(ValueError): seconds(True)

    def test_mb_requires_complete_medium(self):
        row={"id":"release","status":"Official","title":"Album","release-group":{"id":"group"},
             "media":[{"position":1,"track-count":1,"tracks":[{"position":1,"id":"track",
             "title":"Song","length":192000,"artist-credit":[{"name":"Artist"}],
             "recording":{"id":"recording"}}]}]}
        self.assertEqual("recording",musicbrainz(row,"release")["tracks"][0]["recording"])
        row["media"][0]["track-count"]=2
        with self.assertRaises(ValueError): musicbrainz(row,"release")

    def test_itunes_mixed_release_is_rejected(self):
        album={"wrapperType":"collection","collectionId":1,"trackCount":1,"collectionName":"Album"}
        song={"wrapperType":"track","kind":"song","collectionId":1,"trackCount":1,"discCount":1,
              "discNumber":1,"trackNumber":1,"trackId":2,"trackName":"Song","artistName":"Artist","trackTimeMillis":192000}
        raw={"resultCount":2,"results":[album,song]}
        self.assertEqual("2",itunes(raw,1)["tracks"][0]["track_key"])
        song["collectionId"]=3
        with self.assertRaises(ValueError): itunes(raw,1)

if __name__=="__main__":
    unittest.main()

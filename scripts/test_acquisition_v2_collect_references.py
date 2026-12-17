import unittest
from acquisition_v2_collect_references import itunes, musicbrainz, seconds, exo_store_candidates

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
        self.assertEqual("itunes:JP:1",itunes(raw,1,"JP")["release_key"])
        song["trackId"]=None
        with self.assertRaises(ValueError): itunes(raw,1)
        song["trackId"]=2
        song["trackNumber"]=2
        with self.assertRaises(ValueError): itunes(raw,1)
        song["trackNumber"]=1
        song["collectionId"]=3
        with self.assertRaises(ValueError): itunes(raw,1)

    def test_exo_store_discovery_does_not_promote_partial_or_wrong_artist(self):
        album={"wrapperType":"collection","collectionType":"Album","collectionId":1,
               "artistName":"EXO","collectionName":"LOVE SHOT – The 5th Album Repackage","trackCount":15}
        rows=[album,dict(album,collectionId=2,trackCount=4),
              dict(album,collectionId=3,artistName="Other"),
              dict(album,collectionId=4,collectionName="Other"),
              dict(album,collectionId=True),dict(album)]
        self.assertEqual([1],exo_store_candidates({"results":rows,"resultCount":len(rows)}))
        with self.assertRaises(ValueError):
            exo_store_candidates({"results":rows,"resultCount":1})

if __name__=="__main__":
    unittest.main()

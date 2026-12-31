import unittest
from aria_chart_enrichment import classify, agrees, Enrichment

X=dict(market="br",id="apple",isrc="BRABC2600001",title="Canção",credit="A & B",album="Disco",duration_ms=160000)
Y=dict(X,id="yt",credit="A, B",duration_ms=162000,isrc="")
EMPTY=dict(state="failed",hits=[])


def check(items, owners=(), pool=None, status="no_match", linked=(), spotify=EMPTY):
    searches=dict(youtube_music=dict(state="ok",hits=items),spotify=spotify)
    return classify(X,dict(status=status),searches,pool or {},set(owners),None,lambda *_:set(linked))


class EnrichmentTest(unittest.TestCase):
    def test_metadata(self):
        self.assertTrue(agrees(X,Y))
        self.assertTrue(agrees(X,dict(Y,title="Canção (feat. B)",credit="A")))
        self.assertFalse(agrees(X,dict(Y,title="Canção (feat. C)",credit="A")))
        for change in [dict(title="Canção (Live)"),dict(credit="B, A"),dict(credit="A"),
                       dict(duration_ms=162001),dict(duration_ms=0),dict(title="")]:
            self.assertFalse(agrees(X,dict(Y,**change)))

    def test_recovery(self):
        self.assertEqual(check([Y],["a"],{"a":False},"id_metadata_disagreement")["recording"],"a")
        self.assertEqual(check([Y],[],{"a":True},"unique_metadata_candidate")["recording"],"a")
        self.assertEqual(check([Y])["status"],"new_recording_candidate")
        self.assertEqual(check([Y])["recording"],None)
        self.assertEqual(check([dict(Y,album="")])["status"],"candidate_only")
        self.assertEqual(check([])["status"],"unconfirmed")
        self.assertEqual(check([],spotify=dict(state="ok",hits=[dict(X,id="sp")]))["status"],"new_recording_candidate")

    def test_conflicts(self):
        for row in [check([Y],["a","b"],{"a":True},"shared_isrc"),
                    check([Y],["a"],{"a":True},"id_conflict"),
                    check([Y],["a"],{"a":True},linked=["b"]),
                    check([Y,dict(Y,id="second")]),
                    check([Y],spotify=dict(state="ok",hits=[dict(X,isrc="BRABC2600002")])),
                    check([Y],["a"],{},"video_only_id")]:
            self.assertEqual(row["status"],"review")
            self.assertIsNone(row["recording"])

    def test_market_collision(self):
        e=Enrichment([],None)
        e.results=[dict(check([Y]),market=m,metadata=dict(X,isrc=c)) for m,c in [("br","a"),("us","b")]]
        self.assertTrue(all(r["status"]=="review" for r in e.report()))

if __name__=="__main__":unittest.main()

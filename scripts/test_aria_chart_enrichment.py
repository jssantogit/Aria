import unittest
from aria_chart_enrichment import classify, agrees, Enrichment, resolve_editions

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

    def test_editions(self):
        a = dict(X, id="a", album_id="1", explicit=False, isrc="")
        b = dict(a, id="b", album_id="2", album="Single")
        original = dict(spotify=dict(state="ok", hits=[b,a]), youtube_music=EMPTY)
        def run(second, linked=lambda *_: set()):
            return resolve_editions(X, original, {"a": a, "b": second}, linked)
        adjusted, note = run(b)
        self.assertEqual(note["decision"], "unique_album")
        self.assertEqual(adjusted["spotify"]["hits"], [a])
        self.assertEqual(len(original["spotify"]["hits"]), 2)
        for diff, reason in [
            (dict(isrc="BRABC2600002"), "different_isrc"),
            (dict(explicit=True), "explicit_variant"),
            (dict(title="Canção (Live)"), "metadata_changed"),
            (dict(album=""), "missing_album"),
            (dict(duration_ms=161200), "metadata_changed")]:
            adjusted, note = run(dict(b, **diff))
            self.assertIs(adjusted, original)
            self.assertEqual(note["decision"], reason)
        self.assertEqual(run(b, lambda s,i:{i})[1]["decision"], "different_recordings")
        self.assertEqual(run(b, lambda s,i:{i} if i=="b" else set())[1]["decision"], "unresolved_link")
        adjusted, note = run(dict(b, album="Disco"))
        self.assertEqual(note["decision"], "withhold_spotify")
        self.assertEqual(adjusted["spotify"]["hits"], [])
        self.assertEqual(classify(X, dict(status="no_match"), adjusted, {}, set(), None,
                                  lambda *_:set())["status"], "unconfirmed")
        self.assertEqual(resolve_editions(X, original, {}, lambda *_:set())[1]["decision"], "missing_details")

    def test_market_collision(self):
        e=Enrichment([],None)
        e.results=[dict(check([Y]),market=m,metadata=dict(X,isrc=c)) for m,c in [("br","a"),("us","b")]]
        self.assertTrue(all(r["status"]=="review" for r in e.report()))

if __name__=="__main__":unittest.main()

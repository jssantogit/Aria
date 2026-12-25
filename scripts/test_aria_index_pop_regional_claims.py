import unittest
from aria_index_pop_regional_claims import parse,source_id,query,summarize

def row(q,k,mb="",apple="",aoty="",allmusic=""):
    return {"item":{"value":"http://www.wikidata.org/entity/"+q},"kind":{"value":k},
            "mb":{"value":mb},"apple":{"value":apple},"aoty":{"value":aoty},"allmusic":{"value":allmusic}}

class PopClaimsTest(unittest.TestCase):
    def test_typed_claims(self):
        a="00000000-0000-4000-8000-000000000001"
        b="00000000-0000-4000-8000-000000000002"
        out,_=parse([row("Q1","artist",a,"123","12","mn1"),row("Q2","recording",b,"456"),
                     row("Q2","release_group",a,"789"),row("Q3","artist",a),row("Q3","artist",b),
                     row("Q4","recording",apple="12345")])
        by={(r["qid"],r["entity"]):r for r in out}
        self.assertEqual(by[("Q1","artist")]["status"],"scoped_claim_candidate")
        self.assertEqual(by[("Q2","recording")]["status"],"mixed_entity_scope")
        self.assertEqual(by[("Q3","artist")]["status"],"ambiguous_identifier")
        self.assertEqual(by[("Q4","recording")]["mb"],[])
        result=summarize([{"route":"v-pop","rows":out,"complete":True,"pages":1,"http":["http200"]}],{a},set())
        self.assertEqual(result["distinct_shard_overlap"]["artist"],1)
        self.assertEqual(result["source_claim_pairs"],{"album_of_the_year":1,"allmusic":1})
    def test_source_namespace(self):
        self.assertEqual(source_id("https://www.albumoftheyear.org/artist/123-example/","aoty","artist"),"123")
        self.assertEqual(source_id("https://www.albumoftheyear.org/album/123-example.php","aoty","release_group"),"123")
        self.assertIsNone(source_id("https://www.albumoftheyear.org.evil.example/artist/123/","aoty","artist"))
        self.assertIsNone(source_id("https://www.albumoftheyear.org/album/123-example.php","aoty","recording"))
        self.assertIn("wd:Q5398894",query("Q5398894",0))
if __name__=="__main__":unittest.main()

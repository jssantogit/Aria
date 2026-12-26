import sqlite3,unittest
from aria_index_wikidata_taxonomy import SCHEMA,anchors,ingest_details,cycles,detail_query
def row(q,p,v,lang=None):
    value={"value":v}
    if lang:value["xml:lang"]=lang
    return {"q":{"value":"http://www.wikidata.org/entity/"+q},"property":{"value":p},"value":value}
class WikidataTaxonomyTest(unittest.TestCase):
    def test_preserve_typed_edges_and_actual_cycle(self):
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA)
        data=[row("Q1","P279","http://www.wikidata.org/entity/Q2"),row("Q2","P279","http://www.wikidata.org/entity/Q1"),row("Q3","P279","http://www.wikidata.org/entity/Q2"),row("Q3","P31","http://www.wikidata.org/entity/Q4"),row("Q3","alias","Estilo","pt")]
        ingest_details(db,data,{"Q1","Q2","Q3"});cycles(db)
        self.assertEqual(db.execute("SELECT * FROM wd_taxon_cycle ORDER BY child").fetchall(),[("Q1","Q2"),("Q2","Q1")])
        self.assertEqual(db.execute("SELECT COUNT(*) FROM wd_taxon_edge").fetchone(),(4,))
        self.assertEqual(db.execute("SELECT value FROM wd_taxon_label").fetchone(),("Estilo",))
        self.assertIn("wd:Q1",detail_query(["Q1"]))
        with self.assertRaises(ValueError):detail_query(["Q1 } UNION { ?s ?p ?o"])
    def test_duplicate_external_id_is_conflict(self):
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA)
        def a(q):
            return {"q":{"value":"http://www.wikidata.org/entity/"+q},"p":{"value":"http://www.wikidata.org/prop/direct/P9173"},"id":{"value":"same-id"}}
        anchors(db,[a("Q1"),a("Q2")])
        self.assertEqual(db.execute("SELECT * FROM wd_taxon_conflict").fetchall(),[("P9173","same-id")])

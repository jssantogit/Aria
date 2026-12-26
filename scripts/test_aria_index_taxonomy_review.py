import sqlite3, unittest, uuid
from aria_index_consolidated_taxonomy import SCHEMA
from aria_index_taxonomy_review import project
from aria_index_global_artist_inference import SCHEMA as INF_SCHEMA

class TaxonomyReview(unittest.TestCase):
    def test_anchored_parent_and_source_type_not_grants(self):
        with sqlite3.connect(":memory:") as db:
            db.execute("ATTACH DATABASE ':memory:' AS graph")
            db.executescript(SCHEMA.replace("CREATE TABLE ", "CREATE TABLE graph."))
            db.execute("ATTACH DATABASE ':memory:' AS inf")
            db.executescript(INF_SCHEMA.replace("CREATE TABLE ", "CREATE TABLE inf.").replace("CREATE INDEX ", "CREATE INDEX inf."))
            a,b,c=[str(uuid.UUID(int=n)) for n in (1,2,3)]
            db.executemany("INSERT INTO graph.tax_node VALUES(?,?,?,?)",[
                ("aria","parent","Parent","editorial_route"),("aria","missing","Missing","editorial_route"),
                ("mb_genre",a,"Parent","source_genre"),("mb_genre",b,"Child","source_genre"),("mb_genre",c,"Other","source_genre"),
                ("wikidata","Q1","Parent","source_entity_untyped"),("wikidata","Q2","Child","source_entity_untyped"),
                ("wikidata","Q3","Ambiguous","source_entity_untyped"),("wikidata","Q4","Type","source_entity_untyped"),
                ("discogs_style","Child","Child","release_context_label")])
            db.executemany("INSERT INTO graph.tax_edge VALUES(?,?,?,?,?,?,?)",[
                ("aria","parent","mb_genre",a,"editorial_source_mapping","review","existing_mapping"),
                ("wikidata","Q1","mb_genre",a,"external_genre_identifier","wikidata:P8052","source_claim"),
                ("wikidata","Q2","mb_genre",b,"external_genre_identifier","wikidata:P8052","source_claim"),
                ("wikidata","Q3","mb_genre",c,"external_genre_identifier","wikidata:P8052","conflict"),
                ("wikidata","Q2","wikidata","Q1","source_parent","wikidata:P279","source_claim"),
                ("wikidata","Q2","wikidata","Q4","source_instance_of","wikidata:P31","source_claim"),
                ("wikidata","Q2","aria","missing","lexical_candidate","wikidata:label","unique_label_review"),
                ("discogs_style","Child","aria","missing","lexical_candidate","discogs_release_metadata","unique_label_review")])
            db.executemany("INSERT INTO graph.tax_coverage VALUES(?,?,?,?)",[
                ("mb_genre",b,"direct_positive_nonvideo_recording",25),("mb_genre",c,"direct_positive_nonvideo_recording",5),("discogs_style","Child","native_release_count",100)])
            db.execute("INSERT INTO inf.global_artist_genre_inference VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",(1,uuid.UUID(int=99).bytes,2,uuid.UUID(b).bytes,"Child",5,7,5,2,0,7142,1,"predominant_inferred",0,"candidate_new_artist_style"))
            stats,routes,native,dc,parents=project(db)
            self.assertEqual(stats["new_genre_grants"],0)
            self.assertEqual(stats["unmapped_routes"],1)
            self.assertEqual(stats["unmapped_native_tags"],2)
            self.assertEqual([r["label"] for r in native],["Child","Other"])
            self.assertEqual([p["label"] for p in parents],["Child"])
            self.assertEqual(native[0]["source_type_claims"][0]["label"],"Type")
            self.assertEqual(native[0]["artist_inference"]["predominant_inferred:candidate_new_artist_style"],1)
            self.assertIsNone(native[1]["wikidata_anchor"])
            self.assertEqual(dc[0]["native_release_count"],100)
            self.assertIsNone(next(r for r in routes if r["route"]=="missing")["native"])
if __name__=="__main__":unittest.main()

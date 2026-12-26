import sqlite3,unittest
from uuid import UUID
from aria_index_taxonomy_facets import FACETS,NONMUSIC,native_inventory,native_parent_claims,page_facet_recordings
class FacetTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:");self.db.row_factory=sqlite3.Row
        for name in ("base","bank","graph"):self.db.execute("ATTACH DATABASE ':memory:' AS "+name)
        self.db.executescript("""
        CREATE TABLE base.full_genre(id,mbid,tag);
        CREATE TABLE base.global_direct_genre(entity,entity_id,genre,votes);
        CREATE TABLE base.disc_recording(id,mbid,title,credit_id,duration_ms,is_video);
        CREATE TABLE base.disc_credit(id,name);
        CREATE TABLE base.full_genre_quarantine(recording,genre);
        CREATE TABLE bank.route(id,genre_mbid,state);
        CREATE TABLE bank.route_recording(route,recording,recording_mbid);
        CREATE TABLE graph.tax_coverage(namespace,id,metric,count);
        CREATE TABLE graph.tax_edge(src_ns,src_id,dst_ns,dst_id,relation,origin,state);
        CREATE TABLE graph.tax_node(namespace,id,label,kind);
        INSERT INTO base.disc_credit VALUES(1,'Artist');
        """)
        self.mid=FACETS["instrumental"][0]
        self.db.executemany("INSERT INTO base.full_genre VALUES(?,?,?)",[(1,UUID(self.mid).bytes,"instrumental"),(2,UUID(NONMUSIC[0]).bytes,"non-music"),(3,UUID(int=77).bytes,"test genre")])
        self.db.execute("INSERT INTO bank.route VALUES('rock',?,'existing_mapping')",(UUID(int=77).bytes,))
        for i in range(1,20):
            self.db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,1,1000,?)",(i,UUID(int=i).bytes,str(i),int(i==17)))
            self.db.execute("INSERT INTO base.global_direct_genre VALUES('recording',?,1,?)",(i,4 if i<=10 else -1 if i==19 else 2))
            if i%2==0:self.db.execute("INSERT INTO bank.route_recording VALUES('rock',?,?)",(i,UUID(int=i).bytes))
        self.db.execute("INSERT INTO base.full_genre_quarantine VALUES(16,1)")
        self.db.execute("INSERT INTO base.global_direct_genre VALUES('recording',18,2,1)")
        self.db.execute("INSERT INTO graph.tax_coverage VALUES('mb_genre',?,'direct_positive_nonvideo_recording',17)",(self.mid,))
        self.db.executemany("INSERT INTO graph.tax_node VALUES('wikidata',?,?,'external')",[("Q2","Parent"),("Q3","Type"),("Q4","Cycle")])
        self.db.execute("INSERT INTO graph.tax_edge VALUES('wikidata','Q1','mb_genre',?,'external_genre_identifier','wikidata:P8052','source_claim')",(self.mid,))
        self.db.executemany("INSERT INTO graph.tax_edge VALUES('wikidata','Q1','wikidata',?,?,?,?)",[("Q2","source_parent","wikidata:P279","source_claim"),("Q3","source_instance_of","wikidata:P31","source_claim"),("Q4","source_parent","wikidata:P279","quarantined_cycle")])
        self.m={"generation":"g"}
    def tearDown(self):self.db.close()
    def test_facets_are_disjoint_from_grants_and_paged(self):
        p=page_facet_recordings(self.db,self.m,"instrumental",7)
        q=page_facet_recordings(self.db,self.m,"instrumental",100,p["next"])
        rows=p["rows"]+q["rows"]
        self.assertEqual([r["title"] for r in rows],[str(i) for i in range(1,16)])
        self.assertIsNone(q["next"])
        with self.assertRaises(Exception):page_facet_recordings(self.db,self.m,"instrumental",7,p["next"],route="rock")
        filtered=page_facet_recordings(self.db,self.m,"instrumental",100,route="rock")
        self.assertEqual([r["title"] for r in filtered["rows"]],[str(i) for i in range(2,16,2)])
        self.assertTrue(all(r["evidence"]=="direct_positive_source_facet_not_new_genre_grant" for r in rows))
    def test_native_labels_and_parent_claims_remain_typed(self):
        roles={r["tag"]:r["role"] for r in native_inventory(self.db)}
        self.assertEqual(roles,{"instrumental":"reviewed_facet","non-music":"excluded_nonmusic","test genre":"editorial_route"})
        claims=native_parent_claims(self.db,self.mid)
        self.assertEqual({x["relation"] for x in claims},{"source_parent","source_instance_of"})
        self.assertNotIn("Q4",{x["qid"] for x in claims})
        self.db.execute("INSERT INTO graph.tax_edge VALUES('wikidata','Q1','mb_genre',?,'external_genre_identifier','wikidata:P8052','source_claim')",(str(UUID(int=77)),))
        self.assertEqual(native_parent_claims(self.db,self.mid),[])
if __name__=="__main__":unittest.main()

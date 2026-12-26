import json,sqlite3,unittest,uuid
from aria_index_discogs_route_context import project
class ContextTest(unittest.TestCase):
    def test_context_is_not_recording_genre(self):
        mid=str(uuid.UUID(int=1));b=uuid.UUID(mid).bytes
        with sqlite3.connect(":memory:") as db:
            for n in ("base","graph","bank"):db.execute("ATTACH DATABASE ':memory:' AS "+n)
            db.executescript("""
            CREATE TABLE graph.tax_node(namespace,id,label,kind);
            CREATE TABLE graph.tax_edge(src_ns,src_id,dst_ns,dst_id,relation,origin,state);
            CREATE TABLE bank.route(id,genre_mbid,state);
            CREATE TABLE base.dc_release(id,genres,styles);
            CREATE TABLE base.dc_candidate(artist_id,title_key,representative_release);
            CREATE TABLE base.dc_candidate_overlap(artist_id,title_key,status,unique_mb_recording);
            """)
            db.executemany("INSERT INTO graph.tax_node VALUES(?,?,?,?)",[
                ("mb_genre",mid,"death metal","source_genre"),("discogs_style","Death Metal","Death Metal","release_context_label"),
                ("discogs_genre","Death Metal","Death Metal","release_context_label"),("discogs_genre","Non-Music","Non-Music","release_context_label"),
                ("discogs_style","Arabic Pop","Arabic Pop","release_context_label")])
            db.executemany("INSERT INTO bank.route VALUES(?,?,?)",[("death metal",b,"existing_source_mapping"),("arabic pop",None,"unresolved")])
            db.execute("INSERT INTO graph.tax_edge VALUES('discogs_style','Arabic Pop','aria','arabic pop','lexical_candidate','discogs_release_metadata','unique_label_review')")
            db.executemany("INSERT INTO base.dc_release VALUES(?,?,?)",[(1,'["Death Metal"]','["Death Metal","Death Metal"]'),(2,'["Non-Music","Death Metal"]','["Death Metal"]'),(3,'[]','["Arabic Pop"]')])
            db.executemany("INSERT INTO base.dc_candidate VALUES(?,?,?)",[(1,"one",1),(1,"two",2),(2,"three",3),(2,"four",3)])
            db.execute("INSERT INTO base.dc_candidate_overlap VALUES(1,'one','likely_metadata_overlap',99)")
            counts,details=project(db)
            self.assertEqual(counts["release_context_pairs"],2)
            self.assertEqual(counts["candidate_context_pairs"],3)
            self.assertEqual(counts["distinct_native_candidate_keys_with_context"],3)
            self.assertEqual(counts["likely_mb_overlap_context_pairs"],1)
            self.assertEqual(db.execute("SELECT style_labels,genre_labels FROM dc_route_release WHERE release_id=1").fetchone(),(1,1))
            self.assertEqual(db.execute("SELECT COUNT(*) FROM dc_route_candidate_context WHERE likely_mb_recording=99").fetchone()[0],1)
if __name__=="__main__":unittest.main()

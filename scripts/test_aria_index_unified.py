import sqlite3,unittest
from uuid import UUID
from aria_index_unified import SCHEMA,taxonomy,insert_review,add_artwork,SNAPSHOT,mbid

def gid(i):return str(UUID(int=i))
def binding(q,rym,mb=None,parent=None):
    r={"genre":{"value":"http://www.wikidata.org/entity/Q"+str(q)},"rym":{"value":rym}}
    if mb:r["mb"]={"value":mb}
    if parent:r["parent"]={"value":"http://www.wikidata.org/entity/Q"+str(parent)}
    return r

class UnifiedTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:")
        self.db.executescript("CREATE TABLE source(id TEXT PRIMARY KEY); INSERT INTO source VALUES('example'); CREATE TABLE usable_edge(kind TEXT,mbid BLOB);")
        self.db.executescript(SCHEMA)
    def tearDown(self): self.db.close()
    def test_exact_rym_crosswalk(self):
        taxonomy(self.db,{"results":{"bindings":[binding(1,"death-metal",gid(1),2),binding(2,"metal",gid(2)),binding(3,"duplicate",gid(3)),binding(4,"duplicate",gid(4)),binding(5,"missing"),binding(6,"invalid slug",gid(6))]}})
        self.assertEqual(self.db.execute("SELECT rym_id FROM taxonomy_rym_unambiguous ORDER BY rym_id").fetchall(),[("death-metal",),("metal",)])
        self.assertEqual(self.db.execute("SELECT origin FROM taxonomy_parent").fetchall(),[("wikidata:P279",)])
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM taxonomy_rejected").fetchone()[0],1)
    def test_distinct_review_and_signed_membership(self):
        db=self.db
        db.execute("INSERT INTO signed_genre VALUES(?,?)",(mbid(gid(1)),"death metal"))
        db.execute("INSERT INTO signed_recording_genre VALUES(?,?,?)",(mbid(gid(1)),mbid(gid(2)),9))
        q={"schema":1,"scope":"precomputed_review_candidates_not_production","snapshot":SNAPSHOT,"base":{"generation":1797380890},"summary":{"queue_rows":1},"rows":[{"source":"example","mbid":gid(3),"lead_mbid":gid(4),"exact_tag":"death metal","votes":5,"source_origin":"exact_lead_artist_identity_only","status":"snapshot_review_candidate_not_runtime_admission","genre_scope":"direct_recording_plus_official_release_group_positive_no_observed_negative"}]}
        h={"recordings":[{"mbid":gid(3),"lead_mbid":gid(4),"title":"Track","credit":"Artist","duration_ms":123000,"isrcs":["USABC1234567"],"linked_song_ids":["123"]}],"artists":[{"mbid":gid(4),"name":"Artist","apple_id":"456","routes":["death metal"]}]}
        v={"recordings":[{"mbid":gid(3),"apple_id":"123","title":"Track","credit":"Artist","duration_ms":123000,"isrc":"USABC1234567","storefront":"br","proof":"direct_link_and_metadata"}],"artists":[{"mbid":gid(4),"apple_id":"456","name":"Artist","storefront":"br"}]}
        insert_review(db,q,h,v)
        add_artwork(db,{"schema":1,"purpose":"typed_artwork_only_not_catalog_or_playback","snapshot":SNAPSHOT,"rows":[{"kind":"album","mbid":gid(5),"apple_id":"789","proof":"direct_official_release_link"}]})
        self.assertEqual(db.execute("SELECT status,recording FROM catalog_recording_genre ORDER BY recording").fetchall(),[("signed_baseline",mbid(gid(2))),("review_candidate",mbid(gid(3)))])
        self.assertEqual(db.execute("SELECT COUNT(*) FROM verified_provider").fetchone()[0],2)
        self.assertIn(("release_group",mbid(gid(5))),db.execute("SELECT kind,mbid FROM catalog_mbid_entity").fetchall())
        self.assertEqual(db.execute("SELECT COUNT(*) FROM signed_recording_genre").fetchone()[0],1)
if __name__=="__main__":unittest.main()

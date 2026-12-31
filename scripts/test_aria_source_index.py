import gzip,hashlib,json,sqlite3,tempfile,unittest
from pathlib import Path
from aria_source_index import Builder,guid,digest,VERSION
A="12345678-1234-4234-8234-123456789abc"
B="12345678-1234-4234-8234-123456789abd"
R={"schema":1,"sources":[{"id":"test","family":"x","mode":"crosslink","scope":["artist","recording"],"home":"https://example.org","evidence_url":"https://example.org/about"}]}
class SourceIndexTests(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:");self.b=Builder(self.db,R)
    def tearDown(self):self.db.close()
    def test_conflicts_quarantined_and_typed(self):
        self.b.edge("test","artist",A,"1","cc0")
        self.b.edge("test","artist",B,"1","cc0")
        self.b.edge("test","recording",B,"1","cc0")
        report=self.b.finalize()
        self.assertEqual(report["identity_edges_total"],3)
        self.assertEqual(report["identity_edges_usable"],1)
        self.assertEqual(report["external_id_collisions"],1)
        self.assertEqual(self.db.execute("SELECT kind FROM usable_edge").fetchone()[0],"recording")
    def test_scope_and_no_genre_inheritance(self):
        self.b.edge("test","artist",A,"1","cc0")
        self.b.proof("v-pop","artist","mb",A,"artist_context_review","typed","Q123")
        self.assertEqual(self.db.execute("SELECT count(*) FROM proof WHERE kind='recording'").fetchone()[0],0)
        with self.assertRaises(ValueError):self.b.edge("test","work",B,"1","cc0")
    def test_census_counts_digest(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/"c.gz"
            row={"source":"test","entity":"artist","mbid":A,"url_sha256":"a"*64,"external_id":"1","relationship":"other databases","evidence":"mb_core_equivalence_link"}
            with gzip.open(p,"wt") as f:f.write(json.dumps(row)+"\n")
            report={"identity_edges":1,"sources_with_edges":1,"edge_sha256":digest(p),"by_source":{"test":{"artist_edges":1}}}
            self.assertEqual(self.b.census(p,report),1)
            with self.assertRaises(ValueError):self.b.census(p,{**report,"edge_sha256":"0"*64})
    def test_native_vocadb_evidence_separate_from_mb_and_provider(self):
        from aria_source_vocadb import parse_song,DOC
        registry={"schema":1,"sources":[{**R["sources"][0],"id":"vocadb","mode":"licensed_metadata"}]}
        with sqlite3.connect(":memory:") as db:
            b=Builder(db,registry)
            tag={"id":42,"name":"rock","categoryName":"Genres"}
            song={"id":123,"name":"Example","artistString":"Artist","songType":"Original","tags":[{"tag":tag,"count":2}]}
            row=parse_song(song,tag)
            evidence={"schema":1,"source":"vocadb","scope":"direct_native_genre_candidates_not_mb_apple_or_playback","license_url":DOC,"rows":[row],"summary":{"native_genre_pairs":1,"native_recordings":1}}
            self.assertEqual(b.native_vocadb(evidence),1)
            summary=b.finalize()
            self.assertEqual(summary["native_genre_pairs"],1)
            self.assertEqual(summary["native_recordings"],1)
            self.assertEqual(summary["sources_with_candidate_claims"],1)
            self.assertEqual(summary["sources_with_usable_identity"],0)
            self.assertEqual(summary["genre_claims"],0)
            self.assertEqual(summary["provider_bridges"],0)
    def test_candidate_and_provider_id_namespaces(self):
        self.b.observe("v-pop","artist","123","br","metadata")
        self.b.observe("v-pop","recording","123","vn","metadata")
        self.assertEqual(self.db.execute("SELECT count(*) FROM observed").fetchone()[0],2)
        with self.assertRaises(ValueError):self.b.observe("v-pop","recording","oops","br","metadata")
if __name__=="__main__":unittest.main()
